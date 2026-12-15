# Summer Link 蓝牙传书协议 v1.2

- 协议版本：`1`（帧与文件协议不变）
- 安全扩展：9.3.0 起在握手后追加身份签名与 AES-256-GCM 加密帧（第 3.1、5.4 节）；
  旧版对端仍按明文 v1 帧互通
- 传输版本：`BLE L2CAP CoC`（2026-12-12 起）
- 适用版本：Summer Read 9.1.0（手表端） / Summer Link 1.0（手机端）
- 状态：源码与 JVM 单元测试完成；真机双向验证待两台设备执行，见 `test-report.md`

> 通道变更：目标手表 OPPO Watch X2（ColorOS 17 / Android 11）的 SDP 只返回
> A2DP/HFP 等音频服务，没有 SPP，也没有 SummerRead 自定义服务，因此经典
> RFCOMM 无法连接。当前默认通道改为 **BLE L2CAP Connection-oriented Channel**；
> 原有 RFCOMM 源码保留但不再作为默认通道。帧、ACK、SHA-256 与断点续传协议不变。

## 1. 角色与目标

两端使用同一套实现，没有固定的“服务端 / 客户端”角色：

- 任一端都可以 `listenUsingL2capChannel()`/`listenUsingInsecureL2capChannel()`
  等待连接，并用 BLE 广播发布 PSM；
- 任一端都可以扫描 BLE 广播、读取 PSM，并用 `createL2capChannel()` 主动连接；
- 任一端都可以发送或接收文件；
- 双方可以同时发起连接，由确定性的竞争规则收敛到一条连接。

蓝牙地址只用于建立连接，不用于协议身份。协议身份是应用首次启动时生成并持久化的
随机 UUID（`deviceId`），因为 Android 10+ 的蓝牙 MAC 地址可能是随机化的。

## 2. 传输层

| 项目 | 值 |
| --- | --- |
| 服务 UUID | `8e6f2a4c-1b7d-4c9e-9a3f-5d2b8c7e1f60` |
| 广播 | BLE legacy advertising，service data 携带版本与两个 PSM |
| 字节流 | LE L2CAP CoC（`listenUsingL2capChannel` / `createL2capChannel`） |
| 链路安全 | 优先 secure PSM；无 LE 绑定/加密时回退 insecure PSM |
| 应用层安全 | 双方都支持身份认证时，握手后全部帧使用 AES-256-GCM |
| 连接超时 | 10 s |
| 握手超时 | 8 s（含身份签名与安全会话建立） |
| 并发收敛等待 | 700 ms |

### 2.1 广播格式

BLE 广播使用 service data，UUID 为上面的 128 位服务 UUID，数据 5 字节：

```text
[0]      version = 1
[1..2]   securePsm   little-endian，0 表示未提供
[3..4]   insecurePsm little-endian，0 表示未提供
```

广播不包含设备名，避免超过 legacy 31 字节上限；扫描端用地址/名称展示。
服务端同时创建 secure 和 insecure 两个 L2CAP server socket；任意一个成功即可广播。
客户端先尝试 secure PSM，失败后再尝试 insecure PSM。

### 2.2 发现与连接

- 扫描端用 `BluetoothLeScanner` 扫描 15 s，解析 service data 得到 PSM；
- 连接端用 `BluetoothDevice.createL2capChannel(psm)`（或 insecure 版本）；
- L2CAP socket 提供可靠的字节流，直接复用 SRBT 帧；
- 扫描和广播都需要 BLE 中心/外设角色；不依赖 SDP/RFCOMM。

## 3. 帧格式

所有整数为大端序。一帧由 16 字节固定头和变长负载组成。

| 偏移 | 长度 | 字段 | 说明 |
| --- | --- | --- | --- |
| 0 | 4 | magic | 固定 `0x53524254`（ASCII `SRBT`） |
| 4 | 1 | version | 协议版本，当前为 `1` |
| 5 | 1 | type | 消息类型 |
| 6 | 2 | flags | 保留，当前为 0 |
| 8 | 4 | length | 负载字节数，上限 512 KiB |
| 12 | 4 | crc32 | 负载的 CRC32 |
| 16 | N | payload | 负载 |

接收端在分配内存前先校验 `length` 上限，再校验 magic、version 与 CRC32。任一失败
都抛出协议异常并关闭该连接；不会把异常帧交给上层。

`MAX_FRAME_BYTES = 512 * 1024`。文件块默认 16 KiB，因此实际帧远小于上限。

### 3.1 加密帧（9.3.0+，握手后）

身份互验并完成密钥协商后，这条连接上的所有帧改为：

| 偏移 | 长度 | 字段 | 说明 |
| --- | --- | --- | --- |
| 0 | 4 | magic | `0x53524254`（`SRBT`） |
| 4 | 1 | version | `2`（与明文 v1 帧区分） |
| 5 | 1 | type | 消息类型，与明文帧相同 |
| 6 | 2 | flags | 0 |
| 8 | 4 | length | 密文字节数 = 明文 + 16 字节 GCM tag |
| 12 | 4 | crc32 | 密文的 CRC32，只用于传输错误检测 |
| 16 | N | body | AES-256-GCM 密文 + tag |

- nonce = 4 字节方向前缀（HKDF 派生）+ 8 字节单调序号；两个方向前缀不同；
- 认证范围（AAD）是 header 的前 12 字节：改 type 或 length 都会认证失败；
- tag 校验失败立即断开，不把明文交给上层；CRC 失败同样断开；
- 明文上限仍是 512 KiB，接收端先校验长度再分配内存。

## 4. 消息类型

| type | 名称 | 负载 |
| --- | --- | --- |
| 1 | `HELLO` | JSON：协议版本、deviceId、名称、型号、应用名、角色 |
| 2 | `HELLO_ACK` | 同 `HELLO`，由被叫方返回 |
| 3 | `PING` | 空 |
| 4 | `PONG` | 空 |
| 5 | `TEXT` | JSON：id、text、sentAt |
| 6 | `BUSY` | JSON：reason |
| 7 | `ERROR` | JSON：code、message |
| 10 | `OFFER` | JSON：taskId、fileName、size、sha256、chunkSize、mime |
| 11 | `ACCEPT` | JSON：taskId、offset、chunkSize、window |
| 12 | `REJECT` | JSON：taskId、reason |
| 20 | `CHUNK` | 二进制：task UUID(16) + seq(4) + offset(8) + length(4) + data |
| 21 | `ACK` | JSON：taskId、seq、offset、window |
| 22 | `DONE` | JSON：taskId、sha256 |
| 23 | `VERIFIED` | JSON：taskId、ok、savedName/sha256/reason（可选） |
| 24 | `CANCEL` | JSON：taskId、reason |
| 25 | `PAUSE` | JSON：taskId、reason |
| 30 | `SECURE_KEY` | JSON：临时公钥、random、身份签名（只在握手阶段，未加密） |
| 31 | `SECURE_FINISH` | JSON：HMAC finish MAC（只在握手阶段，未加密） |

> `HELLO` / `HELLO_ACK` 在 9.3.0 起还会带可选字段 `identityKey`、`authNonce`、
> `authSig`。旧版解析器忽略未知字段；只带部分身份字段的包会被 9.3.0 直接拒绝。

### 4.1 文本消息

`TEXT` 的 `text` 上限 8 KiB（UTF-8）。用于第一阶段连接自检和简短通知，不用于传文件。

### 4.2 文件身份

- `taskId`：一次传输任务的 UUID，持久化，断点续传时复用同一个值。
- 文件指纹：`size + sha256`。接收端恢复时会核对这两个值；不一致就拒绝，绝不把
  两个不同文件的数据拼在一起。
- 协议没有单独的 `fileId` 字段；`taskId` 与 `(size, sha256)` 共同承担任务 ID 和
  文件 ID 的职责。这样减少一次往返，也避免任务 ID 与文件 ID 不一致。

## 5. 握手

### 5.1 主动连接方（dialer）

1. 扫描 BLE 广播，读取目标设备的 secure/insecure PSM；
2. 创建 L2CAP CoC socket，10 s 内必须 `connect()` 成功；
3. 发送 `HELLO`，`role = dialer`；
4. 读取 `HELLO_ACK`，校验协议版本与 deviceId（不能等于本机）；
5. 创建 `PeerConnection`，进入 700 ms 收敛窗口。

### 5.2 等待方（responder）

1. L2CAP server `accept()` 收到 socket；
2. 8 s 内读取 `HELLO`；
3. 校验版本与 deviceId；
4. 返回 `HELLO_ACK`，`role = responder`；
5. 创建 `PeerConnection`，进入 700 ms 收敛窗口。

### 5.3 双方同时连接

两个 socket 的键定义为：

```text
key = initiatorDeviceId + "|" + responderDeviceId
```

- 主动拨号的一端是 `initiator`，被叫端是 `responder`；
- 两端都收集 700 ms 内完成握手的候选连接；
- 两端都选择字典序最小的 key，关闭其余候选并发送 `BUSY`；
- 由于同一物理 socket 在两端算出的 key 相同，两端的选择必然一致；
- 在收敛完成前不发送任何文件数据，因此重复连接不会把字节拼接进正在传输的文件。

如果收敛结束时已有活动连接且存在未完成传输，新候选一律拒绝；否则允许用更小的
key 替换，替换发生在任何文件字节发送之前。

### 5.4 身份验证与安全会话（9.3.0+）

在 `HELLO` / `HELLO_ACK` 阶段追加可选身份字段：

```text
HELLO:      identityKey(长期公钥) authNonce(32B base64url) authSig
HELLO_ACK:  同上，应答端另生成自己的 authNonce
```

签名内容是长度前缀编码的 `版本 | 角色 | deviceId | nonce | 对端 deviceId | 对端 nonce`，
因此旧签名换 nonce、换角色、换对端都会失败。双方都用 `PeerRegistry` 检查
deviceId ↔ 公钥绑定；撤销或换钥在建立会话之前就断开。

身份验证通过后继续：

1. 双方各自生成临时 EC P-256 密钥对；
2. 拨号端发送 `SECURE_KEY{临时公钥, clientRandom, 签名}`，签名覆盖
   `角色=RESPONDER、双方 deviceId、双方 authNonce、临时公钥、random`；
3. 应答端验证签名，回自己的 `SECURE_KEY`，签名额外绑定拨号端临时公钥与 random；
4. 双方 ECDH 后 HKDF-SHA256 派生双向 AES-256-GCM 密钥、方向 nonce 前缀和
   finish key（salt = `SHA-256(clientRandom | serverRandom)`）；
5. 双方交换 `SECURE_FINISH` = HMAC-SHA256(finishKey, 两个 random + 两个临时公钥 +
   两个 deviceId)，MAC 不符立即断开；
6. 之后所有帧改用第 3.1 节的加密帧。

任何密钥、签名或 MAC 失败都关闭连接，**不回退明文**；旧版对端（完全没有身份字段）
才进入 legacy 明文，且明文连接永远不能自动接收文件。

## 6. 文件传输时序

```text
发送端                                      接收端
  |  OFFER(taskId, name, size, sha256)  -->  |
  |                                          | 选择安全偏移 offset
  |  <--  ACCEPT(taskId, offset, window)     |
  |                                          |
  |  CHUNK(seq, offset, data)          -->   | 校验 seq/offset，写入并 force
  |  CHUNK ...                               |
  |  <--  ACK(seq, offset, window)           | 只在持久化后 ACK
  |  ...                                     |
  |  DONE(taskId, sha256)              -->   |
  |                                          | 完整 SHA-256 校验
  |                                          | 原子发布到书架
  |  <--  VERIFIED(ok, savedName)            |
```

### 6.1 OFFER

发送端在 `SHA-256` 已计算完成后才发送 `OFFER`。文件大小上限 256 MiB；手表端还会
按格式进一步限制（TXT 32 MiB、EPUB 200 MiB）。接收端在 `OFFER` 阶段就拒绝超限文件，
避免传完才失败。

9.4.3 起，文件名策略额外接受 `SummerRead-*.zip` 备份（Summer Read 9.4.3 / Summer Link
1.4 起）；普通 ZIP 仍拒绝。备份 ZIP 的字段、清单和阅读时长格式不由本协议定义，
Summer Link 在整包校验通过后再读取 `manifest.json` 与 `data/reading_stats.json`。
协议帧、UUID、分块和 ACK 字段均未改变。

接收端最多保留 64 条未结束的接收任务（等待确认、传输中、暂停、中断或失败）；
达到上限时优先淘汰最久的“中断/失败”记录及其临时文件，没有可淘汰记录时拒绝新报价。
重复的同任务 OFFER 不会重复创建任务或定时器，避免一个或一组恶意报价无限占满任务表。

### 6.2 ACCEPT 与安全偏移

接收端只接受来自当前连接、且任务仍处于 `WAITING_ACCEPT` 的 `ACCEPT`；旧连接遗留的
手动接受操作不会给新连接授权。接收端是断点偏移的唯一权威：

```text
offset = safeOffset(
    persistedConfirmedOffset,
    tempFileLength,
    totalSize,
    chunkSize
)
```

规则：

1. 临时文件不存在、长度为 0 或短于已记录偏移 → 从 0 开始；
2. 否则取 `min(已确认偏移, 临时文件长度, 总大小)`；
3. 非末尾的偏移按 `chunkSize` 向下对齐；
4. 发送端只从 `ACCEPT.offset` 开始读取源文件。

所以发送端永远不能覆盖接收端尚未确认的字节；已经确认并持久化的数据也不会重复写入。

### 6.3 CHUNK

```text
0..15   task UUID（mostSignificantBits + leastSignificantBits）
16..19  seq（从 0 递增的块序号）
20..27  offset（该块在文件中的绝对偏移）
28..31  dataLength
32..    data
```

接收端接受条件：

- `seq == expectedSeq`；
- `offset == confirmedOffset`；
- `dataLength <= chunkSize`；
- `offset + dataLength <= size`；
- 当前会话存在且未关闭。

重复块（`seq < expectedSeq`）只回 ACK，不重写；缺口或乱序块只回当前 ACK，等待
发送端重传。

### 6.4 ACK 与持久化顺序

接收端在下列时机发送累计 ACK：每 4 个块，或写到最后一块时。

关键顺序固定为：

```text
FileChannel.write → FileChannel.force(false) → 更新任务 JSON 的 confirmedOffset → 发送 ACK
```

只有 `force` 成功且任务状态落盘后，偏移才会被告知发送端。进程在“写盘成功、ACK
未发出”之间崩溃时，恢复偏移会落后于实际数据，重传少量块是无害的；反过来绝不会
出现“ACK 已发但数据未落盘”。

`ACK.offset` 是累计的、已持久化的字节数，不是单块确认。

### 6.5 流控

- 默认窗口 8 个块（128 KiB）；
- 发送端未确认在途块数达到窗口时停止发送；
- 接收端在 ACK 中带回当前窗口（0–64）；
- 窗口为 0 时发送端最多等待 ACK 超时后重传/失败，不会无限写满对方缓存；
- 接收端在 OFFER 阶段检查剩余空间（预留 16 MiB），空间不足直接 `REJECT`。

### 6.6 超时、重传与校验

| 事件 | 处理 |
| --- | --- |
| 8 s 没收到新 ACK | 重传 `ackedOffset..nextOffset` 的所有未确认块 |
| 连续 4 次重传仍无进展 | 任务标记 `INTERRUPTED`，保留偏移等待重连 |
| 60 s 内没有 `ACCEPT` | 发送端中断任务 |
| 90 s 内没有 `VERIFIED` | 发送端中断任务；重连后重新 OFFER |
| CRC 失败 / 非法长度 | 关闭连接，任务可恢复 |
| 最终 SHA-256 不一致 | 删除临时文件、偏移归零、任务 `FAILED`，允许重传 |
| 保存到书架失败 | 保留临时文件，任务 `FAILED`，重试时无需重传数据 |

### 6.7 DONE 与发布

接收端只有在完整文件 SHA-256 与 `OFFER.sha256` 一致后才调用应用层发布回调：

- 手表：`publishUnique` 原子改名到书架目录；同名时自动加 `-1`、`-2`，绝不覆盖；
- 手机：写入 `下载/SummerRead`，由 MediaStore 自动避免覆盖同名文件。

发布成功后接收端才发送 `VERIFIED(ok=true)` 并删除临时文件。任何未完成的 `.part`
文件都不会进入书架。

## 7. 任务持久化与恢复

任务状态写入 `filesDir/bt-tasks.json`，采用“临时文件 + rename”原子替换。持久化字段：

```json
{
  "id": "uuid",
  "direction": "SEND|RECEIVE",
  "peerId": "uuid",
  "peerName": "string",
  "fileName": "book.txt",
  "size": 12345,
  "sha256": "hex",
  "chunkSize": 16384,
  "state": "TRANSFERRING",
  "confirmedOffset": 8192,
  "localPath": "/.../bt-tmp/<id>.part",
  "savedName": null,
  "error": null,
  "createdAt": 0,
  "updatedAt": 0
}
```

进程重启时：

- `TRANSFERRING` / `WAITING_ACCEPT` → `INTERRUPTED`；
- 接收临时文件不存在或短于记录偏移 → 偏移归零；
- 已完成的接收任务保留 `savedName`，不再恢复；
- 超过 7 天且无引用的临时文件被清理；
- 有未完成任务且已开启接收时，连接建立后自动重新 OFFER/恢复。

设备重启后不会自动启动后台服务（Android 14 对开机启动前台服务有限制）；用户打开
应用或服务后，通过持久化任务与已记录的对端地址恢复。该行为在 `compatibility.md`
中列为已知限制。

## 8. 取消、暂停与断开

- `CANCEL`：删除双方临时文件，任务 `CANCELLED`；
- `PAUSE`：双方保留临时文件与已确认偏移，任务 `PAUSED`；重新继续时用同一个
  `taskId` 重新 OFFER，接收端按安全偏移续传；
- 链路断开：任务标记 `INTERRUPTED`，不删除临时文件；有未完成任务时按 5 s 间隔
  最多重连 5 次（用户手动断开除外）；
- 已完成的接收任务不会被迟到的 CANCEL 改回未完成。

## 9. 安全与隐私

- 链路层：优先 secure PSM / secure RFCOMM；没有绑定时回退 insecure 通道。
  链路等级单独标注（链路加密 / 链路保护未知 / 链路明文），不等同于设备可信。
- 身份：每个安装有 EC P-256 长期密钥，握手签名证明对端持有它声明的私钥；
  首次连接只登记为“未确认”，用户接受过文件才记为可信。
- 加密：双方都支持身份认证时，握手后所有帧使用 AES-256-GCM；密钥由临时 ECDH
  经 HKDF-SHA256 派生，每条连接重新生成，不硬编码、不复用 nonce。
- 防重放：nonce 绑定方向前缀和单调序号；重放旧帧会认证失败；新连接重新握手。
- CRC32 只用于发现传输错误，SHA-256 只校验文件内容，两者都不作为身份凭证。
- 降级：旧版明文连接不会被标记为安全，也不会自动接收；界面显示“旧版未加密”。
- 文件名会被规范化：去掉目录、控制字符和 Windows 保留字符；只接受 `.txt` / `.epub`。
- 接收端只写入自己的临时目录，发布时用原子改名；不会按对端给出的路径写文件。
- 传输完全离线，不访问网络；手机端保存到公共下载目录由 MediaStore 管理。

## 10. 兼容性与限制

- 两端必须都安装支持本协议的 Summer Read / Summer Link；旧版本没有该 UUID 服务。
- 依赖 BLE L2CAP CoC 与 BLE 广播/扫描；不支持 BLE 外设模式的手表无法被手机发现。
- 经典 RFCOMM 在部分手表上不暴露 SPP，已不再作为默认通道。
- 首次连接需要在系统蓝牙设置中完成配对；未配对设备点按会触发 `createBond()`。
- 协议版本（v1）不一致时握手失败，不会降级传输；帧版本 `1` 为明文、`2` 为加密帧。
- 新→旧：旧版 `HELLO_ACK` 没有身份字段，新端进入 legacy 明文，只能手动接收。
- 旧→新：旧版 `HELLO` 没有身份字段，新端不签名、不发 `SECURE_*` 帧，双方 legacy。
- 新→新：身份互验 + 加密会话；首次为“未确认”，手动接受后变可信。
- 只带部分身份字段的包、安全握手失败的连接都直接断开，不会退回明文。
- 分块大小当前固定 16 KiB；协议保留 `ACCEPT.chunkSize` 字段，后续可在兼容范围内调整。
- 单文件上限 256 MiB；文本消息上限 8 KiB。
