# 上游接口（临时协议）

## 重要说明

真实的上游服务器地址、连接 ID、Secret 以及生产接口规范**都尚未提供**。本文描述的是为了让客户端可以端到端开发和测试而**自行设计的临时协议** `occupancy.provisional.v1`，它不是任何已存在的生产接口。正式接口确定后，新增一个 `UpstreamClient` 实现替换 `ProvisionalHttpUpstreamClient` 即可，采样、缓存、重试逻辑不需要改。

## 配置优先级

1. 用户在“配置服务器”页保存的地址
2. 构建时注入的出厂地址（`-Poccupancy.defaultServerUrl=`）
3. 都没有 → 状态为“等待配置”，数据只缓存不上报

release 构建只接受 `https://`。连接 Secret 用 Android Keystore 加密保存，界面默认掩码。

## 认证

每个请求携带三个请求头，Secret 本身不出现在请求里：

| 请求头 | 内容 |
| --- | --- |
| `X-Occupancy-Connection-Id` | 连接 ID |
| `X-Occupancy-Timestamp` | 设备 UTC 纪元秒 |
| `X-Occupancy-Signature` | `hex(HMAC-SHA256(secret, METHOD + "\n" + PATH + "\n" + TIMESTAMP + "\n" + SHA256_HEX(body)))` |

## 接口

### 连接测试

`POST {base}/provisional/v1/connection/verify`，签名校验通过返回 200。

### 分钟数据上报

`POST {base}/provisional/v1/occupancy/minutes`

```json
{
  "schema": "occupancy.provisional.v1",
  "connection_id": "dev-connection",
  "records": [
    {
      "record_id": "稳定的记录 ID，重试时不变",
      "camera_id": "设备本地生成的摄像头 ID",
      "minute": "2026-12-16T10:02:00+09:00",
      "occupancy_seconds": [3, 3, null, 3, "…共 60 个…"],
      "generated_at": "记录生成时间",
      "detector_backend": "ONNX_CPU"
    }
  ]
}
```

- `minute`：该分钟起点，ISO-8601 带时区偏移。
- `occupancy_seconds`：恰好 60 个元素，第 i 个对应该分钟第 i 秒。`0` 表示确认无人，正整数为人数，`null` 表示该秒没有有效识别。**`null` 不等于 0。**
- 一次请求最多 60 条记录。

响应：

```json
{ "accepted": ["record_id", "..."], "rejected": [{ "record_id": "...", "reason": "..." }] }
```

### 客户端对响应的处理

| 响应 | 处理 |
| --- | --- |
| 200 | `accepted` 标记为已上报；`rejected` 标记为被拒绝，不再重试 |
| 401 / 403 | 认证失败，数据保留，界面单独提示 |
| 408 / 429 / 5xx / 网络错误 | 保留数据，指数退避重试（5 秒 → 5 分钟） |
| 其他 4xx | 改为逐条提交以隔离有问题的记录 |

服务端需要按 `record_id` 幂等：重复提交应返回 accepted 而不是重复入库。

## 本地 mock 服务器

```bash
python3 tools/mock-upstream/mock_upstream.py [--port 8787] [--connection-id dev-connection] [--secret dev-secret-not-for-production] [--fail]
```

只依赖 Python 标准库，校验签名与记录格式，按 `record_id` 去重，`--fail` 时一律返回 503。默认参数是开发示例，不是生产凭据。

## 需要上游系统配合确认的事项

以下问题在正式对接前必须由上游给出答案，客户端不会用变通手段绕过：

1. **接口形态**：上游目前是否已有接收“每分钟 60 个秒级在场人数”的接口？如果现有接口（例如 Bakery Ops 侧）使用 Bearer Token 且以“进店人次（entries）”为统计口径，那么它与本设备产生的数据口径不同。
2. **不伪造 entries**：在场人数是瞬时快照，无法换算成进店人次。客户端不会为了适配旧接口而提交 `entries=0` 或把快照累加成人次——那会破坏上游的业务统计口径。需要上游新增在场人数字段或独立接口。
3. **认证方式**：HMAC 签名、Bearer Token 或其他；Secret / Token 的下发与轮换方式。
4. **`null` 的表达**：上游是否接受数组中的 `null` 表示缺失秒。
5. **幂等键**：是否接受客户端生成的 `record_id`，或要求以（连接、摄像头、分钟）为键。
6. **补报窗口**：上游允许补报多久以前的数据；客户端当前最长保留 60 天。
7. **时间基准**：以设备时间还是服务器时间为准；是否需要拒绝时钟偏差过大的设备。
8. **摄像头标识**：是否需要在上游预先登记摄像头，`camera_id` 由谁分配。
9. **批量限制与限流**：单次请求的记录数和频率上限。
