# 修复方案 —— sync 不再"把所有人踢出再重进"

> 日期:2026-11-28
> 目标:**解决"sync 同步一下后,所有队伍被踢出/重进、地图据此判全员退出"**
> 配套根因见《交接文档-resync地图误判全员退出.md》;本文件是修正版(上一版方向偏了,已废弃)。

---

## 〇、问题定性(修正版)

**"sync 把所有人踢出再重进" = 服务端/引擎执行了【全量 resync】。**

全量 resync 的机制(引擎 `ad` 类):
```
服务端: 序列化当前完整游戏状态(存档) → engine.bX.a(false,false,true)
客户端: 收到后销毁当前游戏 → y.a(k,1,1,1) 重载存档 → "Resyncing game from server..."
```
客户端**销毁→重建游戏**的这个窗口里,所有队伍被重置/断开。地图脚本(生存图)在这个窗口跑第一次 update(),看到"所有队伍都不是正常状态" → 判定**无人存活 → 全员退出/判输**。

引擎还有另一条 **quick resync**(`ad.v()`):只给所有客户端发一条"quick resync 指令",客户端**只校正命令流,不销毁游戏、不重进**——**不会踢人、不会触发地图误判**。

所以服务端的修复核心:**局内绝不走全量存档重载;需要同步时用 quick resync 或干脆不动。**

---

## 一、改动点清单(全部服务端)

### 1. `CallManage.syncAllPlayer()` 局内分支:去掉全量重载 —— 【最关键】

**文件**:`Server-Core/.../game/manage/CallManage.kt:79`
**现状**:
```kotlin
fun syncAllPlayer() {
    if (gameModule.room.isStartGame) {
        gameModule.gameLinkFunction.allPlayerSync()   // ← 全量存档重载,踢出所有人
        return
    }
    val result = gameModule.gameLinkFunction.syncLobbyPlayers()
    ...
}
```
**改法**:局内分支**不再调 `allPlayerSync()`**。视场景改为:
- 什么都不做(仅打日志 `in_game_sync_skipped reason=...`)—— 局内掉线/人数变化本应由引擎+客户端自己恢复;
- 或改用 **quick resync**:反射调 `ad.v()`(不销毁游戏,见下方工具函数)。

### 2. 审查所有主动 `allPlayerSync()` 调用点

| 位置 | 触发场景 | 处理 |
|---|---|---|
| `ClientCommands.kt:1369` | 玩家/管理员执行 `nuke` 指令 | 删掉 sync(指令本身会同步到客户端) |
| `ClientCommands.kt:1387` | `clone` 指令 | 同上,删掉 |
| `PlayerManage.kt:309`(`pruneStalePlayer` 后) | 移除断线玩家 | 局内不 sync;若在局内,交给引擎掉线处理 |
| `GameVersionServer.kt:831` | 局内新玩家接入 | 需要新玩家拿到整局状态——**此处是唯一该保留全量重载的地方**,只对该玩家单发,不广播全员 |

### 3. 新增 quick resync 工具(服务端可调,不踢人)

**文件**:`LinkGameFunction.kt` 或 `GameEngine.kt`,新增:
```kotlin
fun quickSyncAll() {
    val engine = GameEngine.netEngine
    // 反射调引擎 ad.v() = "Adding quick resync command"
    // 客户端只校正命令流,不销毁游戏、不重进、不触发地图误判
    runCatching {
        val m = engine.javaClass.getMethod("v")
        m.invoke(engine)
    }.onFailure { Log.warn("[Headless] quick sync failed", it) }
}
```
> 注:`ad.v()` 已反编译确认是 public,构造系统指令(u=200 quick resync)广播给所有客户端。风险见下方"风险"节。

### 4. resync 窗口:服务端暂停无人检查,避免补刀 gr()

**文件**:`CallManage.kt:106` `startCheckThread()`
**改法**:记录最近一次 `allPlayerSync`/引擎 resync 时间,`now - t < 30_000` 时跳过本轮无人检查与 `gr()` 分支。避免客户端重载窗口内服务端又判"无人"直接重置,把"踢出"变成"踢出+重置"。

### 5. resync 完成后,立即广播在线队伍状态

**文件**:`LinkGameFunction.kt` `syncFullGameStateForGeneration()` 成功分支
**改法**:全量 resync(仅剩新玩家单发场景)广播后,立刻向所有客户端重发一次 **TEAM_LIST/在线状态**(现有 `refreshLobbyServerInfo` 或引擎 `netEngine.L()`),让地图脚本尽早看到"队伍在线",缩短误判窗口。

---

## 二、引擎侧事实(反编译证据,可复验)

```
javap -c -cp Server-Core/libs/game-lib.jar com.corrodinggames.rts.gameFramework.j.ad
```
- 全量 resync 入口:`a(boolean,boolean,boolean)` —— 打印 "sendResyncSave: reloadCreatedSave: We are not a server"(服务端专用),序列化+广播存档。
- 客户端重载:`a(au)` —— 打印 "Resyncing game from server...",调 `y.a(k,1,1,1)` 销毁游戏重载。
- quick resync 入口:`v()` —— 打印 "Adding quick resync command",发系统指令 u=200,不销毁游戏。
- 引擎自动全量 resync(挡不住):`e(float)` desync 检测 —— 打印 "Resyncing game for ..."(玩家日志里那行就是它)。

---

## 三、为什么这样改能解决用户看到的问题

- 玩家看到的"sync 后全员退出":**源头是服务端 `syncAllPlayer()` 局内走全量存档重载**。
- 改成"局内不重载 / quick resync"后:**没有"销毁游戏"这一步,队伍不会被重置,地图脚本不会看到全员退出,不会判输** → 玩家也就不需要投降。
- 引擎自动的 desync 全量 resync 仍挡不住,但那是"真 desync 必须重载"的兜底,不是日常路径;配合第 4 条(窗口不补刀)和第 5 条(快速恢复在线),把伤害降到最低。

---

## 四、风险与开关

| 改动 | 风险 | 缓解 |
|---|---|---|
| 1/2 局内去掉全量重载 | 若客户端确实需要重载才能拿到新状态(如新单位),会显示不一致 | 保留"新玩家单发"路径;加 `lobby.inGameQuickSync`(默认 true,false=退回旧全量) |
| 3 quick resync 反射 | 引擎混淆名 `v` 在升级后可能变化;quick 修不了深层状态不一致 | 反射失败仅 warn 不崩;`quick resync` 只用于"人只数变化",深度 desync 仍走引擎自动全量 |
| 5 resync 后广播在线 | 多一次网络流量 | 一次 TEAM_LIST 很小 |

---

## 五、建议实施顺序

1. **第 1+2 条**(`syncAllPlayer` 局内分支 + 三个调用点)加开关,默认新行为。→ 立刻消除"日常 sync 踢人"。
2. **第 4 条**(窗口不补刀)同批。
3. **第 3 条**(quick sync 工具)+ **第 5 条**(resync 后恢复在线)观察后加。
4. 观察指标:局内 `Resyncing game for` 出现频率应大幅下降;若仍出现,说明是地图 bug(Cannot find team:9)诱发 desync,需配合修图(治本,非服务端)。