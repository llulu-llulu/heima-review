# AI 页面接入

[AI 助手](../nginx-1.18.0/html/hmdp/ai.html) 由独立的 [JavaScript](../nginx-1.18.0/html/hmdp/js/ai.js) 和 [CSS](../nginx-1.18.0/html/hmdp/css/ai.css) 驱动，无需 Node 构建。其他业务页继续使用 Vue 和 Axios。运行页面与登录步骤见[使用说明](frontend-ai-entry.md)。

## 请求

Nginx 将 `/api/` 转发到 Spring MVC。页面使用 Fetch 携带原始登录令牌，在 45 秒后中止等待。示例可在已登录页面的浏览器控制台中运行。

```js
const response = await fetch("/api/ai/shop/ask", {
  method: "POST",
  headers: {
    "Content-Type": "application/json",
    authorization: sessionStorage.getItem("token")
  },
  body: JSON.stringify({ question: "103茶餐厅的代金券怎么用？", limit: 1 })
})
const result = await response.json()
if (result.success) {
  for (const id of result.data.references) {
    console.log(id, result.data.evidence[id])
  }
}
```

## 响应

- 未登录或登录过期时后端返回 HTTP 401，页面保留输入并展示登录入口。
- `references` 保留来源顺序，`evidence` 按来源 ID 关联文本摘录。页面用 `textContent` 呈现资料和模型输出，店铺和笔记可跳转到详情页。
- `needMoreInfo=true` 时引导用户补充店名、商圈或品类。没有命中资料时不会调用模型。
- 「智能推荐」把数量上限写入 `maxCandidates`，问答使用 `limit`。工具栏切换不会覆盖其他工具已填写的内容。

更多请求字段见 [AI 接口速查](ai-architecture.md)。
