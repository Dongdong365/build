# 专题交接：全量同步与合作生存判负

[维护交接总览](交接文档.md) · [开服说明](README.md)

**本分支修的是「同步读档后查错队伍」，并让原生合作生存按同一真人阵营的有效单位存活来继续。** 不要求玩家改客户端，不停用自动同步，也不改变全量存档的发送范围。以下是当前实现，不以早期「全员被踢」或「quick resync 不读档」的假说为准。

## 一、改了什么

### 读档后恢复正确的判定对象

原端的无头房主是隐藏队伍 `-1`。服务端读档可能把生存任务要检查的队伍重新指向这个隐藏房主，于是检查不到真人总部。

本分支在[网络存档读回成功和原生生存任务更新](Server-Core/src/main/java/net/rwhps/server/dependent/redirections/game/ValueLinkRedirections.kt:41)两个位置介入，只纠正模拟侧的队伍引用 `l.bs`。网络房主 `ad.z` 仍为 `-1`。这不是让某个玩家当网络房主，也没有额外发一条胜负消息给地图。

### 合作生存以真人阵营清场为判负条件

[开局](Server-Core/src/main/java/net/rwhps/server/game/room/ServerRoom.kt:157)记录参战真人的槽位和联盟。这条规则只用于以 `-1` 为网络房主、地图走原生生存任务、且开局真人属于同一联盟的无头服务端。开局后不会根据在线人数重选联盟；多个真人阵营仍走原版规则。

[服务端字节码补丁](Server-Core/src/main/java/net/rwhps/server/dependent/redirections/game/CooperativeSurvivalVerdictTransformer.kt:50)只替换原版「没有活总部」这一个判负条件，保留原生判负的后续流程、波次和其它判定。找不到匹配的引擎分支时，保留原版总部规则。

[队伍引用修复和单位检查](Server-Core/src/main/java/com/corrodinggames/rts/gameFramework/j/HessSurvivalResyncBinding.kt:58)复用同一参战名单：

- 本阵营还有任意有效真人单位就不因没有总部而判负。指挥中心、建造者、载具等都可以；已经移除、毁坏的单位，以及 AI（含同阵营 AI）、敌方、中立、观战和无效槽位的单位不计入。
- 当前真人队伍还有有效单位就保留引用；读档后引用指向 `-1`，或该队伍没了单位，才切到同阵营仍有单位的参战队伍。暂时离线不会改变开局阵营，也不会直接把存活单位算作阵亡。
- 真人阵营真的被清场时走原生判负，不补单位，不清除已经产生的判负标志。旧的任务修复也不会在此模式下清除真实判负。

例如最后一座总部毁了，但 2 号队友还有一名建造者，服务端不会因没了总部结束生存；只剩敌方或同阵营 AI 的单位则不算。普通 5v5、3v3 不受影响。如果原版客户端或地图自定义脚本独立执行了另一条判负规则，本服务端补丁不会覆盖那条规则。

## 二、为什么这样改

下面的调用链来自仓库附带的[引擎字节码](Server-Core/libs/game-lib.jar)：

1. **触发：** 引擎检测到连接失步且达到同步条件时，`ad.e(float)` 打印 `Resyncing game for ...`，再调用 `ad.a(ZZZ)`。日志中的玩家是带同步标记的连接，不是实际收件人名单。全量同步会向符合发送条件的连接广播 [`SYNC(35)`](Server-Core/src/main/java/net/rwhps/server/io/packet/type/PacketType.kt:79)。
2. **读档：** 客户端收到存档后可以在原连接上重载；服务端在发出存档后也会读回。联网读档分支 `y.a(k, ZZZ)` 依照 `ad.z` 找到对应队伍，然后设置 `l.bs`。[无头服启动](Server-Core/src/main/java/net/rwhps/server/plugin/internal/headless/inject/core/link/LinkGameNet.kt:129)早就将 `ad.z` 设为 `n.k(-1)`；不是同步时找不到房主才填 `-1`，也不是拿 0 号玩家的数据当全房快照。
3. **判负：** 服务端进程里的原生生存任务 `f.c(float)` 检查的是**总部的所有者是否就是 `l.bs` 指向的队伍对象**，不计算全房在线数，也不按盟友合并。找不到匹配的存活指挥中心或自定义总部（`bP`）时，会设置判负标志 `f.m`；该标志还可能随后续存档发送。[RW-HPS 自身的结算检查](Server-Core/src/main/java/net/rwhps/server/game/manage/CallManage.kt:169)是另一条路径。

所以这里**同步是触发点，队伍引用才是修复点**。全量同步不是 `KICK(150)`，也不是[断线清理](Server-Core/src/main/java/net/rwhps/server/plugin/internal/headless/inject/net/GameVersionServer.kt:789)；但重载期间仍可能卡顿或有人真实掉线。quick resync 也涉及存档加载，不能当作保证不重载的替代品。

### 原日志的证据边界

原日志要**从下往上读**：开局已报 `Cannot find team:7 / 9`；自动 resync 后先有两条队聊，接着有人明确断线，其中一人重连；团队投降发生在同步之后，末尾三条 `Had no units` 又在投降之后。能确认同步后发生过掉线，不能证明全房被踢、同步当时清空了单位，或当局 `l.bs` 究竟是什么。缺队伍报错也不是判负原因的直接证据。已复现的是上面这条引擎误判路径，不是对原局所有现象的唯一归因。

## 三、复测与验收

按[构建及测试服说明](BUILDING-CN.md#测试服手动触发全量同步)使用新 JAR。只在隔离测试服加 `-Dcnkd.testResync=true`，用原版客户端重开要测的地图。命令输在**服务端控制台**，不加点。

| 命令 | 实际走的路径 | 怎么看日志 |
| --- | --- | --- |
| `testresync` | [直接发起全量同步](Server-Core/src/main/java/net/rwhps/server/plugin/internal/headless/inject/core/link/LinkGameFunction.kt:336)，跳过自动检查。 | `[TestResync] 服务端已执行全量同步流程`；没有 `Resyncing game for ...` 属正常。 |
| `testresync auto` | [模拟一个参战连接失步并达到等待条件](Server-Core/src/main/java/com/corrodinggames/rts/gameFramework/j/HessAutoResyncTest.kt:21)，调用一次原生检查。 | 由引擎生成 `Resyncing game for ...`。它只说明同步开始，不是所有客户端已经加载完成。 |

`auto` 不会持续运行或关闭正式服的自动同步，也不伪造客户端校验包。测试命令要求已开始且地图就绪；`auto` 还需要可用的参战连接和引擎全量失步修复未被禁用。测试结束移除 JVM 参数并重启。

**实际验收**：有真人单位时触发同步，确认原局能继续；随后在同阵营所有总部都被毁、只剩普通建造者或载具的情况下再次验证，服务端不应触发总部判负。让当前引用的队伍失去所有单位，确认还有单位的真人盟友能接替；最后一个真人单位也没了，即使还有敌方或同阵营 AI 单位，服务端应正常判负。普通 5v5、3v3 保持原有胜负。同步后真正需要重新进房的情况，另查断开／重连记录。

`Restored survival team binding after resync: slot=...` 表示这次读档后纠正了引用；`Reassigned survival team binding before mission update: slot=旧 -> 新` 表示判负前换到存活的盟友。无绑定日志不必然是失败，也可能原本就不需要纠正或该局不在适用范围内。

## 四、已验证与未验证

- **本地已验证：** 实际引擎判负分支在无补丁时会因没总部而结束对局；只剩普通建造者或载具仍可继续的路径已做对照。也验证了盟友接替、模拟读档后仍选同阵营、只有同阵营 AI 或敌方单位时仍判负，以及非生存及多真人联盟不接管。五项字节码和阵营单测通过。此前六项控制台命令测试和 `testresync auto` 原生分支探针通过；探针未连接原版客户端。
- **仍需联机复测：** 原始第三方地图、实际运行资源、原版客户端的读档与后续波次。本机 Gradle 曾因 `Unable to establish loopback connection` 未完成打包；独立 JVM 的测试不是发行包验收。
