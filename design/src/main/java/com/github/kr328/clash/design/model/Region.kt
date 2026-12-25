package com.github.kr328.clash.design.model

/**
 * 从节点名本地解析地区，不联网。识别不了归「其他」。
 */
object Region {
    const val ALL = "全部"
    const val OTHER = "其他"

    // 地区名 to 关键词（中文/英文/城市/国旗）；两字母代码单独按词界匹配
    private val table: List<Triple<String, String, List<String>>> = listOf(
        Triple("香港", "HK", listOf("香港", "Hong Kong", "HongKong", "🇭🇰")),
        Triple("台湾", "TW", listOf("台湾", "台灣", "Taiwan", "Taipei", "台北", "🇹🇼")),
        Triple("日本", "JP", listOf("日本", "Japan", "Tokyo", "东京", "Osaka", "大阪", "🇯🇵")),
        Triple("韩国", "KR", listOf("韩国", "韓國", "Korea", "Seoul", "首尔", "🇰🇷")),
        Triple("新加坡", "SG", listOf("新加坡", "Singapore", "狮城", "🇸🇬")),
        Triple("美国", "US", listOf("美国", "United States", "America", "Los Angeles", "洛杉矶", "San Jose", "圣何塞", "Seattle", "西雅图", "New York", "纽约", "Chicago", "芝加哥", "Dallas", "达拉斯", "🇺🇸")),
        Triple("英国", "UK", listOf("英国", "United Kingdom", "Britain", "London", "伦敦", "🇬🇧")),
        Triple("德国", "DE", listOf("德国", "Germany", "Frankfurt", "法兰克福", "Berlin", "柏林", "🇩🇪")),
        Triple("法国", "FR", listOf("法国", "France", "Paris", "巴黎", "🇫🇷")),
        Triple("加拿大", "CA", listOf("加拿大", "Canada", "Toronto", "多伦多", "Vancouver", "温哥华", "🇨🇦")),
        Triple("澳大利亚", "AU", listOf("澳大利亚", "澳洲", "Australia", "Sydney", "悉尼", "Melbourne", "墨尔本", "🇦🇺")),
        Triple("印度", "IN", listOf("印度", "India", "Mumbai", "孟买", "🇮🇳")),
        Triple("荷兰", "NL", listOf("荷兰", "Netherlands", "Amsterdam", "阿姆斯特丹", "🇳🇱")),
        Triple("泰国", "TH", listOf("泰国", "Thailand", "Bangkok", "曼谷", "🇹🇭")),
        Triple("越南", "VN", listOf("越南", "Vietnam", "🇻🇳")),
        Triple("菲律宾", "PH", listOf("菲律宾", "Philippines", "Manila", "马尼拉", "🇵🇭")),
        Triple("马来西亚", "MY", listOf("马来西亚", "Malaysia", "吉隆坡", "🇲🇾")),
        Triple("印度尼西亚", "ID", listOf("印度尼西亚", "印尼", "Indonesia", "Jakarta", "雅加达", "🇮🇩")),
        Triple("俄罗斯", "RU", listOf("俄罗斯", "Russia", "Moscow", "莫斯科", "🇷🇺")),
        Triple("土耳其", "TR", listOf("土耳其", "Turkey", "Istanbul", "伊斯坦布尔", "🇹🇷")),
        Triple("巴西", "BR", listOf("巴西", "Brazil", "🇧🇷")),
        Triple("西班牙", "ES", listOf("西班牙", "Spain", "Madrid", "马德里", "🇪🇸")),
        Triple("意大利", "IT", listOf("意大利", "Italy", "Milan", "米兰", "🇮🇹")),
        Triple("瑞士", "CH", listOf("瑞士", "Switzerland", "Zurich", "苏黎世", "🇨🇭")),
        Triple("瑞典", "SE", listOf("瑞典", "Sweden", "Stockholm", "斯德哥尔摩", "🇸🇪")),
        Triple("波兰", "PL", listOf("波兰", "Poland", "Warsaw", "华沙", "🇵🇱")),
        Triple("阿联酋", "AE", listOf("阿联酋", "迪拜", "Dubai", "🇦🇪")),
        Triple("南非", "ZA", listOf("南非", "South Africa", "🇿🇦")),
        Triple("新西兰", "NZ", listOf("新西兰", "New Zealand", "Auckland", "奥克兰", "🇳🇿")),
        Triple("爱尔兰", "IE", listOf("爱尔兰", "Ireland", "Dublin", "都柏林", "🇮🇪")),
        Triple("奥地利", "AT", listOf("奥地利", "Austria", "Vienna", "维也纳", "🇦🇹")),
        Triple("墨西哥", "MX", listOf("墨西哥", "Mexico", "🇲🇽")),
        Triple("阿根廷", "AR", listOf("阿根廷", "Argentina", "🇦🇷")),
        Triple("智利", "CL", listOf("智利", "Chile", "🇨🇱")),
        Triple("以色列", "IL", listOf("以色列", "Israel", "🇮🇱")),
        Triple("巴基斯坦", "PK", listOf("巴基斯坦", "Pakistan", "🇵🇰")),
        Triple("乌克兰", "UA", listOf("乌克兰", "Ukraine", "Kyiv", "基辅", "🇺🇦")),
        Triple("芬兰", "FI", listOf("芬兰", "Finland", "Helsinki", "赫尔辛基", "🇫🇮")),
        Triple("挪威", "NO", listOf("挪威", "Norway", "Oslo", "奥斯陆", "🇳🇴")),
        Triple("丹麦", "DK", listOf("丹麦", "Denmark", "Copenhagen", "哥本哈根", "🇩🇰")),
        Triple("葡萄牙", "PT", listOf("葡萄牙", "Portugal", "Lisbon", "里斯本", "🇵🇹")),
        Triple("希腊", "GR", listOf("希腊", "Greece", "Athens", "雅典", "🇬🇷")),
        Triple("捷克", "CZ", listOf("捷克", "Czech", "Prague", "布拉格", "🇨🇿")),
        Triple("匈牙利", "HU", listOf("匈牙利", "Hungary", "Budapest", "布达佩斯", "🇭🇺")),
        Triple("罗马尼亚", "RO", listOf("罗马尼亚", "Romania", "Bucharest", "布加勒斯特", "🇷🇴")),
        Triple("哈萨克斯坦", "KZ", listOf("哈萨克斯坦", "Kazakhstan", "🇰🇿")),
        Triple("蒙古", "MN", listOf("蒙古", "Mongolia", "🇲🇳")),
        Triple("柬埔寨", "KH", listOf("柬埔寨", "Cambodia", "🇰🇭")),
        Triple("缅甸", "MM", listOf("缅甸", "Myanmar", "🇲🇲")),
        Triple("尼日利亚", "NG", listOf("尼日利亚", "Nigeria", "🇳🇬")),
        Triple("肯尼亚", "KE", listOf("肯尼亚", "Kenya", "🇰🇪")),
        Triple("埃及", "EG", listOf("埃及", "Egypt", "Cairo", "开罗", "🇪🇬")),
    )

    fun of(nodeName: String): String {
        // 中转节点取箭头后段判地区：「香港中转 → 日本-东京」归日本
        val arrows = listOf("→", "->", "➜", "»", "›", "=>")
        var segment = nodeName
        var bestArrow = -1
        var arrowLen = 0
        for (a in arrows) {
            val idx = nodeName.lastIndexOf(a)
            if (idx > bestArrow) { bestArrow = idx; arrowLen = a.length }
        }
        if (bestArrow >= 0) segment = nodeName.substring(bestArrow + arrowLen)
        return ofSegment(segment) ?: ofSegment(nodeName) ?: OTHER
    }

    /** 取段内最后出现的地区关键词（位置最靠后者胜，同位长词胜）。 */
    private fun ofSegment(text: String): String? {
        val upper = text.uppercase()
        var bestRegion: String? = null
        var bestPos = -1
        var bestLen = 0
        fun consider(region: String, pos: Int, len: Int) {
            if (pos > bestPos || (pos == bestPos && len > bestLen)) {
                bestRegion = region; bestPos = pos; bestLen = len
            }
        }
        for ((region, code, keywords) in table) {
            for (kw in keywords) {
                var idx = text.indexOf(kw, ignoreCase = true)
                while (idx >= 0) {
                    consider(region, idx, kw.length)
                    idx = text.indexOf(kw, idx + 1, ignoreCase = true)
                }
            }
            val codes = if (code == "UK") listOf(code, "GB") else listOf(code)
            for (c in codes) {
                Regex("""(?<![A-Z])""" + c + """(?![A-Z])""").findAll(upper)
                    .forEach { consider(region, it.range.first, c.length) }
            }
        }
        return bestRegion
    }

    fun counts(nodeNames: Collection<String>): List<Pair<String, Int>> {
        val grouped = nodeNames.groupingBy { of(it) }.eachCount()
        val ordered = table.map { it.first }.filter { it in grouped }
        val result = mutableListOf<Pair<String, Int>>()
        result.add(ALL to nodeNames.size)
        ordered.forEach { result.add(it to (grouped[it] ?: 0)) }
        if (OTHER in grouped) result.add(OTHER to (grouped[OTHER] ?: 0))
        return result
    }

    fun matches(nodeName: String, filter: String): Boolean {
        return filter == ALL || of(nodeName) == filter
    }
}
