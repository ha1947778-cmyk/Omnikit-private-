package com.example.data.models

import androidx.annotation.Keep
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Calculate
import androidx.compose.material.icons.rounded.CurrencyExchange
import androidx.compose.ui.graphics.vector.ImageVector
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

enum class ToolCategory(
    val id: String,
    val titleEn: String,
    val titleUr: String
) {
    CALCULATORS("calculators", "Calculator", "کیلکولیٹر"),
    CONVERTERS("converters", "Currency Exchange", "کرنسی کنورٹر")
}

data class OmnikitTool(
    val id: String,
    val titleEn: String,
    val titleUr: String,
    val descriptionEn: String,
    val descriptionUr: String,
    val category: ToolCategory,
    val route: String,
    val icon: ImageVector,
    val isPopular: Boolean = false,
    val requiresInternet: Boolean = false
)

object OmnikitRoutes {
    const val HOME = "home"
    const val DOWNLOAD_PREVIEW = "download/preview"
    const val TOOLS = "tools"
    const val SETTINGS = "settings"

    const val TOOL_CALCULATOR = "tool/calculator"
    const val TOOL_CURRENCY = "tool/currency"
    const val OWNER_DASHBOARD = "owner/dashboard"
}

object ToolCatalog {
    val allTools: List<OmnikitTool> = listOf(
        OmnikitTool(
            id = "calculator",
            titleEn = "Calculator",
            titleUr = "کیلکولیٹر",
            descriptionEn = "Clean arithmetic calculator with decimals and percentages",
            descriptionUr = "سادہ اور تیز حساب کتاب",
            category = ToolCategory.CALCULATORS,
            route = OmnikitRoutes.TOOL_CALCULATOR,
            icon = Icons.Rounded.Calculate,
            isPopular = true
        ),
        OmnikitTool(
            id = "currency",
            titleEn = "Currency Exchange",
            titleUr = "کرنسی ایکسچینج",
            descriptionEn = "Live exchange rates with offline cached fallback",
            descriptionUr = "لائیو کرنسی ریٹس",
            category = ToolCategory.CONVERTERS,
            route = OmnikitRoutes.TOOL_CURRENCY,
            icon = Icons.Rounded.CurrencyExchange,
            isPopular = true,
            requiresInternet = true
        )
    )
}

@Keep
@IgnoreExtraProperties
data class UserBookmark(
    @DocumentId val id: String = "",
    val userId: String = "",
    val toolId: String = "",
    val label: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class OwnerAnalyticsSummary(
    @DocumentId val id: String = "",
    val periodKey: String = "",
    val activeUsers24h: Long = 0L,
    val activeUsers30d: Long = 0L,
    val totalInstallations: Long = 0L,
    val totalApkDownloads: Long = 0L,
    val totalMediaDownloads: Long = 0L,
    @ServerTimestamp val updatedAt: Timestamp? = null
)
