# 门户网站维护

门户源码是 `website/index.html`，图片放在 `website/assets/`。这是独立的静态 HTML 页面，无需安装依赖或构建 AutoWonder 应用。

## 本地预览

在仓库根目录执行：

```sh
python3 -m http.server 8080 --bind 127.0.0.1 --directory website
```

访问 <http://127.0.0.1:8080/>。也可以直接在浏览器打开 `website/index.html`。

## GitHub Stars

发布时，工作流将 AutoWonder 官方仓库的 Stars 数量和获取时间写入首页。有人给官方仓库加 Star 时，GitHub Actions 通过 `watch: started` 触发查询并重新发布门户。

取消 Star 不会触发该事件。工作流保留每小时第 55 分钟的定时检查，以补上取消 Star 或遗漏的更新。定时检查仅在数字变化或页面缺少数字时重新发布。点星或定时检查时查询失败会保留线上版本，等待下次检查。整个过程不提交代码，也无需发布 AutoWonder 应用。

页面优先展示首页和浏览器缓存中较新的数字，超过 10 分钟后会在打开页面或网络恢复时刷新。刷新失败会保留已有数字。如果没有任何可用数据，按钮只显示星标和 Stars，仍可点击前往仓库。

GitHub 可能延迟调度。公开仓库连续 60 天无活动时，[GitHub 会停用定时工作流](https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows#schedule)。可在 Actions → Publish AutoWonder portal 中重新启用并手动运行。

## 视频

六张视频卡片位于 `id="video-library"` 区域。点击卡片或首屏“观看演示”，会在站内弹窗中播放对应视频。

| 入口 | 播放地址 |
| --- | --- |
| 首屏“观看演示”及“产品介绍” | https://cloud.video.taobao.com/vod/fFRE0a0FdIN3AuaujCwPrxqRwYi9r5o5h8QA07CVG24.mp4 |
| 研发解读 | https://cloud.video.taobao.com/vod/qgydaqVwIdfJmUYDDAfsi3bp8BE1VLZgYqiOWW6MKN8.mp4 |
| 客户对谈 | https://cloud.video.taobao.com/vod/j1CM_zv4-YuDY4rZQjNDdlNbEdbXUx9j_ZdIlC2aTbg.mp4 |
| 云栖大会 · 工程实践 | https://cloud.video.taobao.com/vod/4_NbhReuVL29xYT2knbX4QBSlhn94QKHSQvCT65zneQ.mp4 |
| 云栖大会 · 构建与测评 | https://cloud.video.taobao.com/vod/9q5-YF8rcjPldw8A5zxg2hOSaMa-0vNBNKDo9u8s1Xg.mp4 |
| 云栖大会 · 流程重构 | https://cloud.video.taobao.com/vod/UWIe3oTLr2ya4NZ_XCBmhW3Ayl_cvpFBvOc9xd_yCKU.mp4 |

更换视频时，更新对应视频卡片 `a.media-card` 的 `href`。产品介绍更换时，同步更新首屏 `id="video-open"` 的链接。标题和摘要直接在 HTML 中维护。

播放器使用浏览器原生视频控件，支持暂停、音量、进度和全屏；点击关闭、遮罩或按 Esc 会停止播放并释放视频资源，焦点返回原入口。视频在点击后才加载。弹窗提供“在新窗口打开”链接；保留入口的 `target="_blank" rel="noopener noreferrer"`，以支持修饰键打开和不支持弹窗的浏览器。

门户保存用户提供的原始 `cloud.video.taobao.com` 地址，不保存服务跳转后带临时鉴权参数的 CDN 地址，也不将视频文件提交到仓库。后续替换链接时应确认目标访客无需登录即可播放。

## 钉钉群二维码

替换 `website/assets/dingtalk-group.png` 即可更新。保留原始二维码和完整白边，不拉伸或裁剪。页面点击二维码可以查看原图。

## 首次发布

1. 仓库维护者在 **Settings → Pages → Build and deployment → Source** 选择 **GitHub Actions**。
2. 将门户 PR 合入 `main`。
3. 等待 **Publish AutoWonder portal** 工作流成功。如果 `github-pages` 环境要求审批，按仓库规则审批。
4. 访问 <https://aliyun.github.io/alibabacloud-autowonder/>。

后续修改 `website/` 并合入 `main` 后会自动发布。首次启用 Pages 晚于合并时，可手动运行工作流。工作流仅向上游仓库的 Pages 发布，不部署到 fork；无需个人访问令牌。

网站发布与 AutoWonder 应用部署相互独立。
