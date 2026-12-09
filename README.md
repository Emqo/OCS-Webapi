# DeepSeek AI 题库 API (OCS-Webapi)

本项目是基于 Spring Boot 的 DeepSeek AI 题库服务，适用于 [OCS网课助手](https://www.ocsjs.com/) 的自定义题库接口，并内置**本地文件夹知识库（RAG 增强）**功能。打包后生成的 jar 文件可以直接运行，同时提供一个默认配置文件 `application.yml`，用户可以根据自己的 API key、模型和知识库目录修改配置。

> GitHub: <https://github.com/Emqo/OCS-Webapi>

服务端通过 DeepSeek 官方 **OpenAI 兼容协议** 调用模型（`POST https://api.deepseek.com/chat/completions`），无需额外 SDK；接口支持 GET/POST 两种调用方式、可配置跨域（CORS）与可选访问令牌（Token）鉴权，OCS 浏览器脚本可直接 web 调用（`type: "fetch"`）。同一题目默认带内存缓存（24小时，并发防击穿，知识库更新后自动失效），重复刷题不重复消耗 API 额度。

---

## 准备工作

1. 到 [DeepSeek 开放平台](https://platform.deepseek.com/) 注册并创建 API Key。
2. （可选）将你的课件、教材、笔记、题库文件放入程序同级目录下的 `knowledge` 文件夹。

---

## 本地知识库（文件夹即知识库）

无需部署任何外部向量数据库或 Embedding 服务，直接把文件放入知识库目录即可生效：

- **默认目录**：程序同级目录下的 `./knowledge`（首次启动自动创建，可在 `application.yml` 的 `knowledge.dir` 修改），支持**任意层级子文件夹递归扫描**（如 `knowledge/马原/重点笔记.md`、`knowledge/计网/教材.pdf`）。
- **支持格式**：`.txt`、`.md`（自动探测 UTF-8 / GB18030 编码，防 Windows 中文乱码）、`.json`、`.csv`、`.pdf`、`.docx`、`.xlsx`。
- **检索增强（RAG）**：本地构建轻量级中英混合分词 + BM25 内存倒排索引。收到题目时自动检索最相关的 Top-K 文档片段，作为参考资料注入 DeepSeek Prompt 让模型优先依据知识库作答；未命中相关资料时不会增加额外 Token 消耗。
- **自动热重载**：后台定时检测目录文件指纹（自动忽略隐藏文件与 Office `~$` 临时锁文件），增删改文件后无锁自动重建索引，并自动令旧答案缓存失效。
- **单文件容错**：遇到加密/损坏 PDF 或超大文件时仅记录警告并跳过，不影响其他知识库文件正常服务。

---

## 打包内容

打包完成后，`target/` 目录中包含：

- `ocs-webapi-0.0.6.jar`：程序主 jar 包
- `application.yml`：默认配置文件，包含 API key、模型、安全鉴权、多模态视觉及知识库配置

---

## 配置说明

`application.yml` 内容示例：

```yaml
server:
  port: 8080

api:
  # 可选接口访问密钥(留空则不开启鉴权, 公网部署强烈建议设置)
  # 支持 Authorization: Bearer <token> / X-API-Key: <token> / URL 参数 ?token=<token>
  auth-token: ""
  # 允许跨域的来源列表(逗号分隔, 默认 * 兼容 OCS 浏览器脚本)
  cors-allowed-origins: "*"

deepseek:
  api:
    # 在 https://platform.deepseek.com 申请 API Key
    key: REPLACE_WITH_YOUR_KEY
    # DeepSeek 官方 OpenAI 兼容协议地址
    url: https://api.deepseek.com/chat/completions
    # 模型: deepseek-flash(默认, 快且便宜) / deepseek-v4-pro(更强, 更贵更慢), 也可按平台实际模型名填写
    model: deepseek-flash
    # 采样温度(thinking 为 true 时无效, 不会发送)
    temperature: 1.0
    # 单次回答最大 token 数
    max-tokens: 1024
    # 深度思考模式: 更准但更慢、更贵
    thinking: false
    # 调用 DeepSeek 的响应超时(秒)
    timeout-seconds: 60
    # 遇到 429 / 5xx / 瞬时网络错误时的最大重试次数(0 表示不重试)
    max-retries: 2
    # 上游 DeepSeek API 最大并发请求数(0 或负数表示不限制)
    max-concurrency: 8
    cache:
      # 内存答案缓存: 同题不重复调用 API
      enabled: true
      max-size: 1000
      expire-hours: 24
    vision:
      # 图片/公式多模态看图解题(适配 OCS 新版图片题优化)
      # 若主模型本身支持视觉, 设为 true 即可(下方 url/key/model 留空将复用主配置)
      # 若主模型仅支持纯文本, 可单独配置一个 OpenAI 兼容视觉模型(如 Qwen-VL / Gemini / GPT-4o)
      enabled: false
      url: ""
      key: ""
      model: ""
      max-images: 6

knowledge:
  # 是否启用本地文件夹知识库(纯 RAG 增强)
  enabled: true
  # 知识库目录路径(支持子目录递归扫描; 放进文件夹的文件即为知识库)
  dir: ./knowledge
  # 是否自动监听文件夹变动并热重载
  auto-reload: true
  # 目录变动检查周期(秒)
  reload-interval-seconds: 5
  # 单个知识片段的目标字符数
  chunk-size: 500
  # 相邻片段重叠字符数(防止跨段丢信息)
  chunk-overlap: 80
  # 每次检索注入 Prompt 的最相关片段数量
  top-k: 4
  # 最低相关性得分阈值(低于该值不注入, 避免无关资料干扰作答)
  min-score: 0.15
  # 注入 Prompt 的知识库上下文总字符数上限
  max-context-chars: 2500
  # 单个文件最大大小限制(MB)
  max-file-size-mb: 20

spring:
  application:
    name: ocs-webapi
```

> 也可以把 `application.yml` 放在 jar 同目录，修改后重启即可生效，无需重新打包。

## 运行方式

Release 页面提供三种运行方式（均与同目录的 `application.yml` 及 `knowledge/` 文件夹配合使用）：

1. **Windows 绿色免装 Java 版**：下载 `ocs-webapi-0.0.6-win-x64.zip`，解压后填好 `application.yml` 中的 `deepseek.api.key`，直接双击 `ocs-webapi.exe`。
2. **Windows 单文件 EXE（需本机 Java 17+）**：下载 `ocs-webapi-0.0.6.exe` 与 `application.yml` 放同一目录，双击运行。
3. **跨平台 JAR（需 Java 17+）**：下载 `ocs-webapi-0.0.6.jar` 与 `application.yml` 放同一目录，执行：

```bash
java -jar ocs-webapi-0.0.6.jar
```

程序启动后，会监听配置文件中指定的端口（默认 8080），自动扫描 `./knowledge` 文件夹并提供题库接口。

## 题库接口配置示例

在 OCS 脚本中添加以下题库配置（**推荐最新版 POST 配置，已完整适配 OCS 图片/公式题优化，不会触发兼容性警告**）：

```json
[
  {
    "name": "DeepSeek AI题库",
    "homepage": "http://localhost:8080",
    "url": "http://localhost:8080/api/search",
    "method": "post",
    "contentType": "json",
    "type": "fetch",
    "data": {
      "title": "${title}",
      "type": "${type}",
      "options": "${options}",
      "images": {
        "handler": "return (env) => env.images || []"
      },
      "suggestion_title": {
        "handler": "return (env) => env.suggestion_title || ''"
      },
      "suggestion_options": {
        "handler": "return (env) => env.suggestion_options || ''"
      }
    },
    "handler": "return (res) => res.code === 1 ? [res.data.question, res.data.answer] : [res.message, undefined]"
  }
]
```

> - 若需要真正看图/识别公式解题，请在 `application.yml` 中将 `deepseek.api.vision.enabled` 设为 `true`（主模型不支持视觉时，可单独填写支持视觉的 OpenAI 兼容模型地址与 Key）；未开启时会自动平滑降级为纯文本作答。
> - 同时也向后兼容旧版 GET / POST（仅传 `title` / `type` / `options`）；若启用了 `api.auth-token`，可在 URL 后拼接 `?token=你的密钥` 或在请求头传入 `Authorization: Bearer 你的密钥` / `X-API-Key: 你的密钥`。

> 提示：若浏览器提示跨域失败，可在 OCS 题库配置里把 `type` 改为 `"GM_xmlhttpRequest"`（油猴脚本需在头部添加 `@connect localhost`）。

## 题目类型兼容说明

`type` 字段兼容 OCS 的字符串枚举与数字形式：

| type | 题型 | 答案输出约定 |
| --- | --- | --- |
| `single` / `1` | 单选题 | 只输出选项字母，如 `A` |
| `multiple` / `2` | 多选题 | 字母用 `#` 分隔，如 `A#C` |
| `judgement` / `3` | 判断题 | 只输出 `正确` 或 `错误` |
| `completion` / `4` | 填空题 | 输出简短答案本身，多个空用 `#` 按顺序分隔 |
| 其他/留空 | 其他 | 输出简短准确的答案本身 |

## 答案格式

OCS 不会渲染 Markdown，答案会原样填入输入框或用于选项匹配，因此接口统一返回**纯文本**：

- 自动去掉 `**加粗**`、`` `代码` ``、`#` 标题、列表编号、链接、引号、"答案:"前缀和多余换行（保留数学乘法 `a * b` 中的 `*`）；
- 单选题只返回字母（如 `A`），多选题用 `#` 分隔（如 `A#C`），兼容换行或单行选项格式；
- 判断题统一返回 `正确` 或 `错误`；
- 填空题返回答案本身，多个空用 `#` 按顺序分隔（如 `甲#乙`）；
- 答案里如果出现其他 OCS 分隔符（`;`、`；`、`|` 等）会替换成中文逗号，避免被误切分。

## 接口返回格式

```json
{
  "code": 1,
  "message": "成功",
  "data": {
    "question": "中国梦是什么？",
    "answer": "实现中华民族伟大复兴，本质是国家富强、民族振兴、人民幸福。"
  }
}
```

失败（包括参数缺失、JSON 非法、未授权等）时统一返回 `code: 0`，`message` 为错误原因，`data` 为 `null`。

## 其他接口

- `GET /api/health`：健康检查，返回 `OK`（免鉴权）。
- `GET /api/kb/status`：查看知识库运行状态（目录、版本、已索引文件列表、分块总数、跳过/失败文件及原因）。
- `POST /api/kb/reload`：手动触发知识库全量扫描与索引重建。
- `GET /api/kb/search?q=关键词&topK=4`：调试检索接口，预览问题命中的知识库片段与相关性得分。
