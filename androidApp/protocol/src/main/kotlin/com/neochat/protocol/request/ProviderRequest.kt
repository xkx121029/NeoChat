package com.neochat.protocol.request

import com.neochat.protocol.NoticeCode

/** 请求构造过程中产生的非致命提示（providers.md §3.1 的剥离/降级），由上层在流开始时发出。 */
public data class RequestNotice(
    public val code: NoticeCode,
    public val params: Map<String, List<String>> = emptyMap(),
)

/** 已序列化请求 + 它带来的提示。请求字节与提示都是确定性的（request-golden 判据）。 */
public data class ProviderRequest(
    public val spec: HttpRequestSpec,
    public val notices: List<RequestNotice> = emptyList(),
)
