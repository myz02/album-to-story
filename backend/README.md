# 相册日记后端

## 素材库

服务用 Node.js 22，依赖 Python 3、Pillow 和 imageio-ffmpeg。运行 `node server.mjs` 前，在服务器私有环境文件里配置至少 32 字符的 `ALBUM_STORY_TOKEN`。默认只监听 `127.0.0.1:4191`。华为云部署路径是 `~/services/album-story`，以普通用户的 systemd 服务运行。

通过 SSH 进入服务目录后，可用 `. ./service.env` 和 `set -a` 加载环境变量（先执行 `set -a`，随后执行 `set +a` 恢复默认）。也可以把 4191 通过 SSH 转发到本机，运行本机发布程序。通过 HTTPS 连接也受支持，但当前部署没有公开素材接口。

```sh
node library.mjs upload ./photo.jpg
node library.mjs vision --allow-dashscope PHOTO_ID
node library.mjs draft '周末随手拍' '确认过的正文' PHOTO_ID
node publish.mjs x DRAFT_ID
```

素材库保存原件和单独的发布副本。原件没有下载路由。发布副本里的图像经重编码清除元数据，视频经处理去掉容器和轨道元数据。试点限 200 个素材、总计 1 GB，照片最多 12 MiB、视频最多 64 MiB。请避免把真实身份、门牌或地址写进待发布文案。

画面识别由阿里云百炼 Qwen-VL 执行。把项目的中国站 `DASHSCOPE_API_KEY` 放进服务私有环境文件，重启服务。每次识别要明确同意把最多四张照片副本交给百炼。返回观察和一段中文草稿，由使用者确认、修正，再保存。视频暂只存储和处理元数据，不做画面识别。

## 发布程序

不加 `--publish` 只预览存档中的草稿，不请求社交平台。带 `--publish` 才提交，发布程序需在能连接对应平台接口的设备运行。账号授权由账号持有人通过平台 OAuth 完成，令牌在发布设备的环境变量中提供。

| 平台 | 本版支持 | 配置 |
| --- | --- | --- |
| X | 一至四张照片加正文 | `X_ACCESS_TOKEN`（OAuth 用户授权，需帖子和媒体写权限） |
| Instagram | 单图或最多十张的轮播 | 专业账号及发布权限。设置 `INSTAGRAM_ACCESS_TOKEN`、`INSTAGRAM_ACCOUNT_ID`、`INSTAGRAM_GRAPH_VERSION`、`INSTAGRAM_STAGING_ORIGIN`、按顺序设置 `INSTAGRAM_IMAGE_URLS_JSON`。需把发布副本放到经授权、可被 Meta 下载的短期 HTTPS 地址，程序发布前会校验文件哈希。 |
| YouTube | 一段 MP4 加标题和描述 | `YOUTUBE_ACCESS_TOKEN`（包含上传权限）。必须显式选择 `--privacy=private\|unlisted\|public` 之一和 `--made-for-kids` 或 `--not-for-kids`。 |

每个草稿、每个平台提交一次后会在本机留下记录。如果提交过程中网络中断，先到平台确认结果，再决定是否重试。

华为云上的发布进程可用 `~/services/album-story/publish-through-proxy` 启动。它只给该进程启用本机需认证的 Mihomo 代理，素材库的回环请求仍直连。订阅链接和代理配置保存在发布账号的私有目录，不存入代码。订阅节点目前手动更新。三个平台的匿名 API 已返回 HTTP 响应，完整授权与实际发布尚未验证。

## App 账号授权

服务端接收官方 OAuth 回调。部署时设置 `ALBUM_STORY_PUBLIC_URL` 为稳定 HTTPS 域名，并把各平台的 `/oauth/{instagram|x|youtube}/callback` 路径登记为回调地址。在反向代理上关闭 OAuth 回调与临时素材链接的访问日志，避免落盘认证码和签名。素材服务的其他操作仍要求素材库访问密钥。

在服务环境文件配置 `INSTAGRAM_CLIENT_ID` / `INSTAGRAM_CLIENT_SECRET`、`X_CLIENT_ID` / `X_CLIENT_SECRET`、`YOUTUBE_CLIENT_ID` / `YOUTUBE_CLIENT_SECRET`。按需启用其中一组，Instagram 还要设置 `INSTAGRAM_GRAPH_VERSION`。不要把客户端密钥或 OAuth 令牌打包进 APK。

对 Instagram 统一登录，另设 `INSTAGRAM_UNIFIED_CONFIG_ID`，并把 Meta 应用编号和应用密钥填入上述 Instagram 客户端字段。OAuth 授权时选择一个 Instagram 专业账号。

App 提交草稿后，服务按平台发起后台任务。Instagram 的签名图片地址仅在用户确认发布后生成，30 分钟过期。YouTube 项目需自行配置 Data API 和 OAuth 授权范围。账号未配置时，App 会显示「后台待配置」。

## 上传后用 GPT 自动发布

这条流程要求用户在 App 中确认本次素材和目标平台。服务复用私有素材库，把一至四张去除元数据的照片副本交给 OpenAI Responses API。YouTube 仍发布所选的一段 MP4，文案根据同组照片生成。服务以任务编号去重。平台返回结果不明确时，任务显示待核对。

从 OpenAI API 支持的地区运行调用服务，在服务私有环境中配置 `OPENAI_API_KEY`。可用 `OPENAI_CAPTION_MODEL` 指定支持图片输入和结构化输出的模型，默认为 `gpt-4.1-mini`。平台开发者应用、HTTPS 回调、账号授权和发布进程也需要配置。
