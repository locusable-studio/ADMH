package com.locusable.admh.data.memory

import com.locusable.admh.R

internal data class CategoryIcon(val key: String, val drawable: Int, val label: Int, val hints: String)

// Persist keys, never resource IDs or model-generated artwork.
internal object CategoryIcons {
    val all = listOf(
        CategoryIcon("box", R.drawable.ic_box, R.string.cat_box, "物品 收纳 存放 物品位置 盒子 item storage belongings"),
        CategoryIcon("wallet", R.drawable.ic_cat_wallet, R.string.cat_wallet, "钱包 收支 财务 收入 消费 支出 记账 money spending budget finance"),
        CategoryIcon("scale", R.drawable.ic_cat_scale, R.string.cat_scale, "测量 数值 体重 体温 体脂 秤 measurement weight readings"),
        CategoryIcon("child", R.drawable.ic_cat_child, R.string.cat_child, "孩子 小孩 成长 亲子 宝宝 儿童 family baby kid parenting"),
        CategoryIcon("work", R.drawable.ic_cat_work, R.string.cat_work, "工作 公文包 会议 项目 决策 职场 business briefcase project meeting"),
        CategoryIcon("food", R.drawable.ic_cat_food, R.string.cat_food, "饮食 吃饭 美食 餐饮 菜谱 早餐 午餐 晚餐 cooking diet meal recipe"),
        CategoryIcon("heart", R.drawable.ic_cat_heart, R.string.cat_heart, "心形 健康 运动 医疗 睡眠 心率 锻炼 health fitness sleep exercise"),
        CategoryIcon("idea", R.drawable.ic_cat_idea, R.string.cat_idea, "灵感 想法 灯泡 创意 点子 创作 inspiration bulb creativity"),
        CategoryIcon("book", R.drawable.ic_book_a, R.string.cat_book, "书籍 学习 阅读 读书 笔记 课程 study reading learning"),
        CategoryIcon("calendar", R.drawable.ic_calendar_days, R.string.cat_calendar, "日历 计划 日程 纪念日 安排 schedule date plan"),
        CategoryIcon("pin", R.drawable.ic_cat_pin, R.string.cat_pin, "地点 旅行 旅游 位置 出行 地址 地图 travel location place trip"),
        CategoryIcon("tag", R.drawable.ic_cat_tag, R.string.cat_tag, "标签 其他 通用 general other")
    )

    fun byKey(key: String) = requireNotNull(all.find { it.key == key }) { "请选择图标目录中的 icon_key" }

    fun suggest(name: String, description: String): CategoryIcon {
        fun match(text: String) = all.flatMap { icon ->
            (icon.key+" "+icon.hints).split(' ').map { it to icon }
        }.filter { (word,_) ->
            if (word.first() in 'a'..'z') text.split(Regex("[^A-Za-z]+")).any { it.equals(word,true) }
            else text.contains(word)
        }.maxByOrNull { it.first.length }?.second
        return match(name) ?: match(description) ?: byKey("tag")
    }
}
