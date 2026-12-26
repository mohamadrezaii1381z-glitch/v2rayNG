package com.v2ray.ang.enums

enum class RoutingType(val fileName: String) {
    WHITE("custom_routing_white"),
    BLACK("custom_routing_black"),
    GLOBAL("custom_routing_global"),
    WHITE_IRAN("custom_routing_white_iran"),
    WHITE_RUSSIA("custom_routing_white_russia"),

    /** Default: recognised Iranian, Chinese and Russian sites open without the proxy. */
    DIRECT_IR_CN_RU("custom_routing_direct_ir_cn_ru")
}
