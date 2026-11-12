# config.example.json 字段说明

> JSON 文件本身不允许写注释，所以字段含义集中记在本文件里。
> 校对依据：`pc_agent/config.py`（`AGENT_VERSION = "1.0"`）。下表的字段名、类型、默认值与代码逐字一致。
> 本文件只是说明文档，程序不会读取它；真正生效的是 `config.json`。

## 一、怎么用（首次配置 3 步）

1. 把 `pc_agent/config.example.json` 复制一份，改名为同目录下的 `pc_agent/config.json`。
2. 生成一个随机 token，填进 `config.json` 的 `"token"`：

   ```powershell
   .venv\Scripts\python.exe -c "import secrets; print(secrets.token_hex(16))"
   ```

   把输出的 32 位十六进制字符串原样填入（手机端要填同一个值）。
3. 双击项目根目录的 `启动DeskLink.bat`。窗口里出现版本号与 `http://<本机IP>:8765/status` 就表示启动成功。

> `config.json` 含真实 token，已写入 `.gitignore`，**不要提交、不要发给别人**。
> `config.example.json` 里的 token 永远保持空字符串。

## 二、字段对照表

| 字段 | 类型 | 默认值 | 这个字段干什么用的 |
|---|---|---|---|
| `token` | 字符串 | `""`（但键必须存在） | 手机与电脑共享的口令，电脑端用它校验 `/ws` 和 `/status` 请求；**缺这个键会直接启动失败**，值填空串则不校验口令并打一条 WARN（仅限本机调试）。 |
| `port` | 整数 | `8765` | 电脑端监听的 TCP 端口，`/ws` 与 `/status` 共用这一个端口；必须是 1..65535 的整数。 |
| `pcName` | 字符串 | `""` | 电脑显示名，会随 `hello` 帧发给手机；留空则自动使用 Windows 主机名。 |
| `logLevel` | 字符串 | `"INFO"` | 日志级别，决定窗口和 `logs\agent.log` 记录多少内容；只能是 `DEBUG`、`INFO`、`WARNING`、`WARN`、`ERROR`、`CRITICAL` 之一。 |
| `debug.enabled` | 布尔 | `false` | 是否打开 Debug 通道；关闭时 Debug 帧被完全忽略、零开销，只有排查问题时才设为 `true`。 |
| `debug.mockPerfIntervalMs` | 整数 | `1500` | Debug 打开时，模拟性能数据（`mockPerf`）每隔多少毫秒推送一次；范围 100..60000。 |
| `collectors.afterburner.enabled` | 布尔 | `false` | 是否启用 MSI Afterburner 采集器（读取温度/频率等硬件数据）；默认关闭，不影响其他功能。 |
| `collectors.afterburner.host` | 字符串 | `"127.0.0.1"` | Afterburner 共享内存/网络接口所在主机；通常就在本机。 |
| `collectors.afterburner.port` | 整数 | `82` | Afterburner 的端口，必须是 1..65535 的整数。 |
| `collectors.afterburner.username` | 字符串 | `"MSIAfterburner"` | 连接 Afterburner 使用的用户名，按它默认值填写即可。 |
| `collectors.afterburner.password` | 字符串 | `""` | 连接 Afterburner 使用的密码，默认没有密码，留空即可。 |

## 三、配置文件查找顺序

`pc_agent/config.py` 按下面的优先级找配置，找到哪个用哪个：

1. 命令行参数 `--config <路径>` 指定的文件；
2. 环境变量 `DESKLINK_CONFIG` 指向的文件；
3. `pc_agent/` 目录下与 `config.py` 同级的 `config.json`（默认，双击 `.bat` 走的就是这个）。

## 四、常见错误

- **提示「配置缺少必填字段 token」**：`config.json` 里没有 `token` 这一行。补上 `"token": "你的32位十六进制"`。
- **提示「找不到配置文件」**：忘了把 `config.example.json` 复制成 `config.json`，或文件名多写了 `.example`。
- **提示「port 必须在 1..65535 之间」**：端口写成了字符串或超出范围。
- **提示「logLevel 必须是 ... 之一」**：级别拼错了（大小写不敏感，但拼写要对）。
- **提示「监听 0.0.0.0:8765 失败」**：端口被占用。用 `netstat -ano | findstr :8765` 查占用进程。
