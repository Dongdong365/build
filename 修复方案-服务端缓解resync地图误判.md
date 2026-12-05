# 修复方案 —— 服务端缓解"resync 后地图判全员退出"

> 日期:2026-11-28
> 配套根因分析见《交接文档-resync地图误判全员退出.md》
> 本文只讲**服务端能改的**。引擎 jar 内部的自动 resync 挡不住,但服务端能控制自己触发的路径与时机。

---

## 〇、前置认知:两条 resync 路径,服务端只能控一半

| 路径 | 触发者 | 能否在服务端挡 |
|---|---|---|
| **引擎自动 resync**(`ad.e(float)` desync 检测,`Resyncing game for ...`) | 引擎内部(某个连接 desync 计数 `c.y>=4` 且时间到) | ❌ 挡不住,只能"事后观察/延迟叠加动作" |
| **服务端主动 resync**(`engine.bX.a(false,false,true)`) | 服务端代码 | ✅ 可完全控制时机 |

**本次玩家日志里的 `Resyncing game for ...` 是引擎自动路径。** 所以修复重点要放在:**a) 减少会诱发引擎 desync 的局内服务端动作;b) resync 发生时不让服务端再补刀(无人检查/再 prune);c) 消除"全员失败状态滞留局内"这个让地图必然误判的前提。**

---

## 方案一(核心):无存活队伍时,服务端主动 resync 直接跳过,走正常结算

**改动位置**:`Server-Core/.../inject/core/link/LinkGameFunction.kt`
- `isFullGameSyncReady()`(:62) 加一个队伍存活检查
- `fullGameSyncOnGameThread()`(:329) 在执行 `engine.bX.a(false,false,true)` 前再挡一道

**判断"无存活"用现有字段,别新加引擎调用**:
- 服务端视角:`room.playerManage.graceProtectedHumanPlayerCount() <= 0`(CallManage.kt:245 同款)
- 引擎视角:`gameModule.gameHessData.getGameOverData() != null`(CallManage.kt:214 已用)—— 引擎已判定有胜负/结束
- 玩家级:`teammate.survive == false`(StartModeSurrenderSupport.kt:304 已用)

**思路**:发起全量 sync 前,若 `getGameOverData()!=null || 存活玩家数==0`,返回 `FullGameSyncResult(false, IllegalStateException("no_survivors_skip_resync"))`,让上层走 gr() 正常结算,而不是把"已输状态"再同步一遍、再让地图误判一次。

```kotlin
// 伪代码,插在 LinkGameFunction.fullGameSyncOnGameThread() 开头
if (!hasAnySurvivingHuman()) {
    return IllegalStateException("full_game_sync_skipped_no_survivors")
}
```
`hasAnySurvivingHuman()` 用 `playerManage.playerGroup` 里 `isAi || isConnectedHumanPlayer(it)` 且 `survive` 不为 false 的计数(参考 `countConnectedParticipants`,PlayerManage.kt:239)。

**收益**:服务端主动 sync 不再"存档一次已输状态"。**风险**:低。

---

## 方案二:团队投降通过后,直接推进结算,不留在局内

**改动位置**:`Server-Core/.../support/StartModeSurrenderSupport.kt`
- `completeTeamSurrender()`(:343) 在"投票通过、提交全部成功"之后(:453 附近,acknowledgement 发完)

**思路**:全员投降通过时,调
```kotlin
StartModeGameOverReturnSupport.onSettle(gameModule, "team_surrender")
// 或 room.gr(),视 onSettle 语义选择;参考 CallManage.kt 里 verdict/time_limit 的用法
```
投降通过 = 该队伍已无人想打。与其让"已投降、单位已毁"的状态继续留在局内等地图慢慢判,不如服务端主动推进结算。**这直接消除"全员失败状态滞留局内被后续 resync 放大"的前提。**

**收益**:投降后立刻走向结算,不给 resync 夹带失败状态的机会。**风险**:中——需确认 `onSettle` 与"按游戏结果正常结算"的现状不冲突(玩家提示文案写着"本局会按游戏结果正常结算",注意别破坏该预期)。**建议**:加开关 `lobby.settleImmediatelyOnTeamSurrender`(默认 true),随时可关。

---

## 方案三:局内移除断线玩家后,不再走全量 allPlayerSync

**改动位置**:
- `Server-Core/.../game/manage/CallManage.kt:79` —— `syncAllPlayer()` 局内分支
- `Server-Core/.../game/manage/PlayerManage.kt:298` —— `pruneStalePlayer()` 末尾的 `syncAllPlayer()`

**现状**:局内 `syncAllPlayer()` 直通 `allPlayerSync()`(全量存档重载)。断线玩家被 prune 后,只要有这个调用,就全量重载一次——大图+慢客户端=长时间黑屏/重载窗口=地图误判高发。

**改法**:
1. `pruneStalePlayer()` 之后,若 `room.isStartGame` 且有其他在线玩家:**不要全量 sync**。断线恢复本应由客户端引擎处理(掉线→共享控制/AI 接管),服务端只需 `sendSystemMessage` 通知。
2. 保留全量 sync 只给:**房间已回大厅**时(此时走 `syncLobbyPlayers` 轻量刷新,本来就是分流过的)。
3. 若确有必须全量 sync 的场景(如新玩家加入局内),走**方案一**的存活检查兜底。

**收益**:大幅减少局内全量 resync 触发次数。**风险**:中——需验证去掉 sync 后,掉线玩家槽位在客户端是否会被正确回收/显示。建议先加日志观察:prune 后 5 秒内是否出现 `desync`/`Resyncing game for`。

---

## 方案四:检测到 resync 发生时,服务端暂停"无人检查/自动 gr" 45 秒窗口

**改动位置**:`Server-Core/.../game/manage/CallManage.kt` `startCheckThread()`(:106)
- AutoCheckTask 每秒跑。若 `StartModeGameOverReturnSupport.isSettling() || room.isGameOverResetInProgress()` 会 return(已有)。
- **加**:若"最近发生过 resync"(新开关/原子时间戳,或复用 `engineSyncInProgress`),跳过本轮的无人检查 + `gr()` 分支,避免在客户端重载窗口误判"无人"直接 gr()。

```kotlin
// startCheckThread 顶部,isSettling 判断后加:
if (isResyncInFlightRecently()) return@newTimedTask
```
`isResyncInFlightRecently()`:记录上次 `engine.bX.a(ZZZ)`/`allPlayerSync` 的时间戳,`now - t < 30_000` 返回 true。

**收益**:resync 重载窗口(可能十几秒)服务端不再补刀 gr()。**风险**:低。

---

## 方案五:区分两条 resync 路径的日志 + 统计,便于观测

**改动位置**:`LinkGameFunction.kt` `syncFullGameStateForGeneration()`(:138)
- 已有 `engineSyncInProgress`(AtomicBoolean)。加一行 `Log.clog("[Headless] full_game_sync_trigger reason=...")`。
- 引擎自动路径(`Resyncing game for ...`)是引擎自己打的,服务端检测不到调用栈,但可以**在 AutoCheckTask 里 grep 不到**;替代方案:用 `java.lang.instrumentation`/反射包装 `ad.e(float)` 太重,**不建议**。改为:服务端主动 sync 全部打日志,日后看到"有 `Resyncing game for` 但服务端没打触发日志"即为引擎自动路径——**用排除法定位**。

**收益**:复盘能分清"谁触发的 resync"。**风险**:无。

---

## 建议实施顺序

1. **方案二**(投降→结算)+ **方案一**(无存活跳过 sync):改动最小、收益最大,先做,各加开关。
2. **方案三**(prune 后不全量 sync):需观察,单独一个提交,便于回滚。
3. **方案四**(resync 窗口暂停无人检查):兜底,可与 1 同批。
4. **方案五**(日志):随手加。

## 明确不改/做不到的
- **引擎自动 resync**(`ad.e(float)`):在引擎 jar 内,服务端反射改状态风险高,**不做**。
- **客户端地图脚本判定延迟**:第三方图,服务端管不到,只能让图作者修 `Cannot find team:9` + 判定延迟。
- **`Cannot find team:9` 修图**:见根因文档方向 1,这是防"desync 复发"的治本项,但属地图侧。