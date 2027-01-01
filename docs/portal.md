# 门户网站维护

官网首页和文档中心共用 `npm run build:pages`，一次生成中英文静态页面。两处都支持宽屏布局和深浅主题，构建及预览时无需启动 AutoWonder 应用。GitHub Pages 上的站点根目录为 `/alibabacloud-autowonder/`。

读者可以用右上角的地球图标切换中英文，用太阳或月亮图标切换主题。主题默认跟随系统。手动切换后，浏览器会记住偏好，首页和文档中心共用这些设置。

## 更新首页与公共控件

| 要修改的内容 | 维护位置 |
| --- | --- |
| 首页结构 | `website/index.html` 是含 `{{语义键}}` 占位符的模板。新增文案时，在模板中引用对应的键。 |
| 首页文案 | 在 `frontend/src/shared/i18n/locales/{zh-CN,en-US}/portal.json` 中用相同的键维护中英文，包括按钮、图片替代文本和无障碍标签。 |
| 首页样式、脚本与图片 | `website/assets/` |
| 首页和文档中心的公共控件与页脚 | 在 `frontend/scripts/pages/layout.jsx` 中维护 `Preferences` 和 `Footer`，共用样式在 `website/assets/shared.css`。页脚文案来自两种语言的 `portal.json`。 |
| 语言和主题偏好的读取、保存与切换 | `website/docs/preferences.js` |

## 更新文档中心

文档中心沿用门户版式，与 AutoWonder 应用内的帮助中心共用以下内容。更新源文件后，重新构建即可同步到门户。

| 要修改的内容 | 维护位置 |
| --- | --- |
| 章节标题、正文与小节目录 | `frontend/public/help/content.json`（中文）和 `content.en-US.json`（英文）。两种语言保持相同的章节和小节 ID，已有 ID 用于外部链接，请保留。 |
| Runtime Hooks 章节、分组名称、导航短标题 | `frontend/src/shared/i18n/locales/{zh-CN,en-US}/help.json` 中的 `runtimeHooks`、`groups` 和 `chapterLabels`。文档中心独有的按钮、搜索提示等界面文案位于同一文件的 `portal` 中。 |
| 章节编排、分组起点、目录锚点和图片主题切换规则 | `frontend/src/features/help/helpContent.ts`。 |
| 截图、示意图和下载附件 | `frontend/public/help/assets/`。Markdown 中使用 `/help/assets/` 路径，发布时转换为站内相对路径。 |

两处的本页目录共用 `sections`。请按正文顺序登记二至四级标题，`level` 默认为 2，子标题分别设为 3 和 4。标题过长时可用 `navTitle` 提供简短的目录名称。无需进入目录的引导语可用加粗段落。

例如，中文正文引用 `/help/assets/16-zh-CN.png`，英文正文引用 `/help/assets/16-en-US.png`。对应的四个文件为 `16-zh-CN-light.png`、`16-zh-CN-dark.png`、`16-en-US-light.png` 和 `16-en-US-dark.png`。请在两种语言下分别检查浅色和深色显示效果。

只调整文档中心的版式或交互时，修改 `website/docs/` 下的样式和脚本，或 `frontend/scripts/pages/` 下的静态页面生成逻辑。

## 本地预览

浏览器直接打开 `website/index.html` 会看到未替换的模板占位符。预览首页或文档中心都需要先构建站点。准备好 Node.js 24 和 Python 3 后，在仓库根目录执行以下命令。

```sh
cd frontend
npm ci --ignore-scripts --no-audit --no-fund
npm run build:pages
cd ..
python3 -m http.server 8080 --bind 127.0.0.1 --directory target/pages-site
```

| 页面 | 中文 | English |
| --- | --- | --- |
| 官网首页 | [中文首页](http://127.0.0.1:8080/) | [English home](http://127.0.0.1:8080/en/) |
| 文档中心 | [中文文档](http://127.0.0.1:8080/docs/) | [English documentation](http://127.0.0.1:8080/docs/en/) |

`build:pages` 会重新生成并自动检查 `target/pages-site/`，请勿手动修改或提交这个目录。修改源文件后，保持预览服务运行，在另一个终端的仓库根目录执行 `npm --prefix frontend run build:pages` 并刷新浏览器。依赖发生变化时，先在 `frontend/` 目录重新执行上面的 `npm ci` 命令。

## 版本迭代

中英文首页在构建时读取仓库根目录的 [VERSION](../VERSION)，再从 [CHANGELOG.md](../CHANGELOG.md) 中找到版本号完全匹配的条目，使用标题中记录的发布日期。版本号或日期有更新时，将这两个文件中的任一变更合入 `main` 即可触发 Pages 自动发布。首页只展示版本号和日期，具体改动可通过卡片下方的链接查看。

如果版本号格式有误、找不到唯一对应条目或日期无效，构建会报错，已发布的页面保持不变。请按[社区发布规范](community/upstream-sync-guide.md#required-changelog)核对源文件。

## GitHub Stars

发布时，工作流将 AutoWonder 官方仓库的 Stars 数量和获取时间写入首页。有人给官方仓库加 Star 时，GitHub Actions 通过 `watch: started` 触发查询并重新发布门户。

取消 Star 不会触发该事件。工作流保留每小时第 55 分钟的定时检查，以补上取消 Star 或遗漏的更新。定时检查仅在数字变化或页面缺少数字时重新发布。点星或定时检查时查询失败会保留线上版本，等待下次检查。整个过程不提交代码，也无需发布 AutoWonder 应用。

页面优先展示首页和浏览器缓存中较新的数字，超过 10 分钟后会在打开页面或网络恢复时刷新。刷新失败会保留已有数字。如果没有任何可用数据，按钮只显示星标和 Stars，仍可点击前往仓库。

GitHub 可能延迟调度。公开仓库连续 60 天无活动时，[GitHub 会停用定时工作流](https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows#schedule)。可在 Actions → Publish AutoWonder portal 中重新启用并手动运行。

## 视频

八张视频卡片位于 `id="video-library"` 区域。点击卡片或首屏“观看演示”，会在站内弹窗中播放对应视频。

| 入口 | 播放地址 |
| --- | --- |
| 首屏“观看演示”及“产品介绍” | https://cloud.video.taobao.com/vod/fFRE0a0FdIN3AuaujCwPrxqRwYi9r5o5h8QA07CVG24.mp4 |
| 研发解读 | https://cloud.video.taobao.com/vod/qgydaqVwIdfJmUYDDAfsi3bp8BE1VLZgYqiOWW6MKN8.mp4 |
| 客户对谈 | https://cloud.video.taobao.com/vod/j1CM_zv4-YuDY4rZQjNDdlNbEdbXUx9j_ZdIlC2aTbg.mp4 |
| 云栖大会 · 工程实践 | https://cloud.video.taobao.com/vod/4_NbhReuVL29xYT2knbX4QBSlhn94QKHSQvCT65zneQ.mp4 |
| 云栖大会 · 构建与测评 | https://cloud.video.taobao.com/vod/9q5-YF8rcjPldw8A5zxg2hOSaMa-0vNBNKDo9u8s1Xg.mp4 |
| 云栖大会 · 流程重构 | https://cloud.video.taobao.com/vod/UWIe3oTLr2ya4NZ_XCBmhW3Ayl_cvpFBvOc9xd_yCKU.mp4 |
| 生产实战 | https://cloud.video.taobao.com/vod/zG1ikm0yRxsD0w23HnY51SaEcqdYooCU8VhXRN4GwjA.mp4 |
| 沙龙分享 | https://cloud.video.taobao.com/vod/Th2VDkQIRR0cM5nRTPGIeKWWyBTYQP9NwYD9t2BhgJA.mp4 |

更换视频时，在 `website/index.html` 中更新对应视频卡片 `a.media-card` 的 `href`。产品介绍更换时，同步更新首屏 `id="video-open"` 的链接。标题和摘要在中英文 `portal.json` 中同步维护。

播放器使用浏览器原生视频控件，支持暂停、音量、进度和全屏。点击关闭、遮罩或按 Esc 会停止播放并释放视频资源，焦点返回原入口。视频在点击后才加载。弹窗提供“在新窗口打开”链接。保留入口的 `target="_blank" rel="noopener noreferrer"`，以支持修饰键打开和不支持弹窗的浏览器。

门户保存用户提供的原始 `cloud.video.taobao.com` 地址，不保存服务跳转后带临时鉴权参数的 CDN 地址，也不将视频文件提交到仓库。后续替换链接时应确认目标访客无需登录即可播放。

## 钉钉群二维码

替换 `website/assets/dingtalk-group.png` 并重新构建即可更新中英文首页。保留原始二维码和完整白边，不拉伸或裁剪。点击二维码可以查看原图。

## 首次发布

1. 仓库维护者在 **Settings → Pages → Build and deployment → Source** 选择 **GitHub Actions**。
2. 将门户 PR 合入 `main`。
3. 等待 **Publish AutoWonder portal** 工作流成功。如果 `github-pages` 环境要求审批，按仓库规则审批。
4. 访问 <https://aliyun.github.io/alibabacloud-autowonder/>。

门户、共享帮助内容、页面生成脚本、前端依赖或发布工作流的变更合入 `main` 后会自动触发发布。工作流先将 Stars 数量写入首页模板，再运行 `npm run build:pages` 生成中英文首页和文档中心，检查通过后只上传 `target/pages-site/`。完整的触发路径见 [pages.yml](../.github/workflows/pages.yml)。

首次启用 Pages 晚于合并时，可手动运行工作流。工作流仅向上游仓库的 Pages 发布，无需个人访问令牌。网站发布与 AutoWonder 应用部署相互独立。
