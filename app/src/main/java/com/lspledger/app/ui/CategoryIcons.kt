package com.lspledger.app.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountBalanceWallet
import androidx.compose.material.icons.rounded.AttachMoney
import androidx.compose.material.icons.rounded.CardGiftcard
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.Checkroom
import androidx.compose.material.icons.rounded.ChildCare
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.DirectionsTransit
import androidx.compose.material.icons.rounded.ElectricBolt
import androidx.compose.material.icons.rounded.EmojiEvents
import androidx.compose.material.icons.rounded.Fastfood
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.Flight
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LocalBar
import androidx.compose.material.icons.rounded.LocalCafe
import androidx.compose.material.icons.rounded.LocalHospital
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pets
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.Restaurant
import androidx.compose.material.icons.rounded.Savings
import androidx.compose.material.icons.rounded.ShoppingBag
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.TrendingUp
import androidx.compose.material.icons.rounded.VolunteerActivism
import androidx.compose.material.icons.rounded.Work
import androidx.compose.ui.graphics.vector.ImageVector

data class CategoryIconOption(
    val key: String,
    val label: String,
    val icon: ImageVector
)

/**
 * Pure vector icon registry (sharp at any DPI) for built-in and user-customized categories.
 */
object CategoryIcons {
    val all: List<CategoryIconOption> = listOf(
        CategoryIconOption("restaurant", "餐饮", Icons.Rounded.Restaurant),
        CategoryIconOption("fastfood", "快餐", Icons.Rounded.Fastfood),
        CategoryIconOption("cafe", "奶茶咖啡", Icons.Rounded.LocalCafe),
        CategoryIconOption("bar", "聚餐", Icons.Rounded.LocalBar),
        CategoryIconOption("transit", "公共交通", Icons.Rounded.DirectionsTransit),
        CategoryIconOption("car", "打车加油", Icons.Rounded.DirectionsCar),
        CategoryIconOption("flight", "旅行", Icons.Rounded.Flight),
        CategoryIconOption("shopping", "购物", Icons.Rounded.ShoppingBag),
        CategoryIconOption("clothes", "服饰", Icons.Rounded.Checkroom),
        CategoryIconOption("phone", "数码通讯", Icons.Rounded.PhoneAndroid),
        CategoryIconOption("home", "居住", Icons.Rounded.Home),
        CategoryIconOption("electric", "水电燃气", Icons.Rounded.ElectricBolt),
        CategoryIconOption("entertainment", "游戏娱乐", Icons.Rounded.SportsEsports),
        CategoryIconOption("movie", "电影", Icons.Rounded.Movie),
        CategoryIconOption("music", "音乐会员", Icons.Rounded.MusicNote),
        CategoryIconOption("fitness", "运动健身", Icons.Rounded.FitnessCenter),
        CategoryIconOption("medical", "医疗健康", Icons.Rounded.LocalHospital),
        CategoryIconOption("study", "学习书籍", Icons.Rounded.MenuBook),
        CategoryIconOption("pets", "宠物", Icons.Rounded.Pets),
        CategoryIconOption("child", "亲子母婴", Icons.Rounded.ChildCare),
        CategoryIconOption("gift_heart", "人情礼金", Icons.Rounded.VolunteerActivism),
        CategoryIconOption("salary", "工资", Icons.Rounded.AccountBalanceWallet),
        CategoryIconOption("bonus", "奖金绩效", Icons.Rounded.EmojiEvents),
        CategoryIconOption("invest", "理财收益", Icons.Rounded.TrendingUp),
        CategoryIconOption("redpacket", "红包", Icons.Rounded.CardGiftcard),
        CategoryIconOption("savings", "储蓄收入", Icons.Rounded.Savings),
        CategoryIconOption("work", "兼职副业", Icons.Rounded.Work),
        CategoryIconOption("money", "零花退款", Icons.Rounded.AttachMoney),
        CategoryIconOption("other_expense", "其他", Icons.Rounded.ReceiptLong),
        CategoryIconOption("category", "通用", Icons.Rounded.Category)
    )

    private val byKey: Map<String, ImageVector> = all.associate { it.key to it.icon }

    fun resolve(key: String?, fallbackName: String = ""): ImageVector {
        if (!key.isNullOrBlank()) {
            byKey[key]?.let { return it }
        }
        return byKey[defaultKeyForName(fallbackName)] ?: Icons.Rounded.Category
    }

    fun defaultKeyForName(name: String): String = when {
        name.contains("餐饮") || name.contains("饭") || name.contains("外卖") -> "restaurant"
        name.contains("奶茶") || name.contains("咖啡") -> "cafe"
        name.contains("交通") || name.contains("地铁") || name.contains("公交") -> "transit"
        name.contains("购物") || name.contains("超市") -> "shopping"
        name.contains("居住") || name.contains("房租") || name.contains("物业") -> "home"
        name.contains("水电") || name.contains("电费") -> "electric"
        name.contains("娱乐") || name.contains("游戏") -> "entertainment"
        name.contains("医疗") || name.contains("药") -> "medical"
        name.contains("学习") || name.contains("书") -> "study"
        name.contains("工资") || name.contains("薪") -> "salary"
        name.contains("奖金") || name.contains("报销") -> "bonus"
        name.contains("理财") || name.contains("收益") -> "invest"
        name.contains("红包") -> "redpacket"
        name.contains("其他收入") -> "savings"
        name == "其他" || name.contains("其他支出") -> "other_expense"
        else -> "category"
    }
}
