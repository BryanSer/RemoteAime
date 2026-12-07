# RemoteAime

在局域网的网页上查看和切换多台设备的 `aime.txt` 卡号。每台设备有自己的历史记录。卡号固定为 20 位 ASCII 数字，前导零会保留。

## 构建

准备 Java 17 或以上版本。在项目根目录把 `local.properties.example` 复制为 `local.properties`，把 `remoteAime.serverUrl` 设置为其他设备能访问的服务器 HTTP 地址，例如 `http://remoteaime.local:18765`。局域网设备无法解析 `.local` 时，可以配置服务器的局域网 IP。

```sh
./gradlew packageApps
```

Windows 上运行 `gradlew.bat packageApps`。同一次构建在 `build/release` 下生成两个分发目录。

如果构建机已安装 Node.js，可在本地配置中设置 `remoteAime.useSystemNode=true` 来复用它。

在 `local.properties` 设置 `remoteAime.clientToken` 后，本地构建会把同一个连接令牌打进服务端和客户端 JAR。复制这组 JAR 和对应脚本即可使用，客户端启动时会自动使用内置令牌。该配置留空时，服务器继续使用自己保存的令牌，客户端启动时提示输入。

| 目录 | 内容 |
| --- | --- |
| `server` | `remoteaime-server.jar`，内置网页和 API，以及启动脚本 |
| `client` | `remoteaime-client.jar` 和 Windows、macOS/Linux 启动脚本 |

## 启动

1. 在服务器上运行 `start-server.sh` 或 `start-server.bat`，然后用浏览器打开配置的服务器地址。默认端口为 `18765`。
2. 把客户端 JAR 和适用的 `start-client` 脚本复制到每台设备存放 `aime.txt` 的目录，然后运行脚本。
3. 如果客户端提示输入令牌，在服务器上以 `--print-client-token` 参数运行服务端启动脚本获取令牌，再将其输入客户端。
4. 在网页选择设备。可输入新卡号，或点击该设备历史中的卡号直接切换。目录里缺少文件时，首次保存会创建文件。

客户端主动连接服务器，只有服务器需要接收入站连接。网页免登录，使用 HTTP，适合可信的局域网。

电脑和手机浏览器使用同一个服务器地址。手机加入同一局域网后，可直接在 Safari 或 Chrome 打开网页。窄屏下页面改用单列布局，点「切换设备」展开设备列表。

## 运行设置

| 环境变量 | 用途 |
| --- | --- |
| `REMOTE_AIME_SERVER_URL` | 覆盖启动脚本中的本地服务器地址，两端使用同一地址 |
| `REMOTE_AIME_BIND_HOST` | 服务端监听地址，默认为 `0.0.0.0` |
| `REMOTE_AIME_DATA_DIR` | 服务端历史和令牌目录，默认为用户主目录下的 `.remoteaime` |
| `REMOTE_AIME_CLIENT_TOKEN` | 覆盖服务端和客户端使用的内置令牌。使用该变量时，两端需要设置相同的值 |
| `REMOTE_AIME_DEVICE_NAME` | 覆盖网页显示的设备名称 |
| `REMOTE_AIME_DEVICE_ID` | 覆盖设备识别码。需要跨目录迁移时保留历史，可在迁移前后使用同一个明确设置的识别码 |

客户端从 JAR 所在目录读取单行卡号，替换时保留原有 UTF-8 BOM 和行尾。离线后网页会标明状态，重连时重新同步实际文件。历史记录保存在服务器本机，重启后仍可查看。

## 发布

公开发布时用以下命令生成发行包。

```sh
./gradlew packageApps -PremoteAime.publicBuild=true
```

`build/public-release` 包含通用启动脚本和无内置令牌的 JAR。`build/release` 是局域网部署包，其中的 JAR 可能含令牌，脚本可能含本地域名。
