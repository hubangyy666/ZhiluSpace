package com.zhilu.space.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zhilu.space.R
import com.zhilu.space.ui.theme.*

/** 封面引用视频片头后的讲课画面，浏览列表时不再请求网络。 */
@DrawableRes
fun courseCover(videoId: String): Int = when (videoId) {
    "mit_6_006_02" -> R.drawable.course_mit_02
    "mit_6_006_03" -> R.drawable.course_mit_03
    "mit_6_006_04" -> R.drawable.course_mit_04
    "mit_6_006_05" -> R.drawable.course_mit_05
    "mit_6_006_06" -> R.drawable.course_mit_06
    "mit_6_006_07" -> R.drawable.course_mit_07
    "mit_6_006_08" -> R.drawable.course_mit_08
    else -> R.drawable.course_mit_01
}

@Composable
fun CourseCover(videoId: String, modifier: Modifier = Modifier, duration: String? = null, playIcon: Boolean = false) {
    Box(modifier.clip(RoundedCornerShape(12.dp)).background(Mint)) {
        AsyncImage(model = courseCover(videoId), contentDescription = "课程视频画面",
            modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        if (playIcon) {
            Box(Modifier.align(Alignment.Center).size(34.dp).background(Color.Black.copy(alpha = .45f), CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.PlayArrow, null, tint = Color.White, modifier = Modifier.size(23.dp))
            }
        }
        duration?.let {
            Text(it, color = Color.White, fontSize = 10.sp, modifier = Modifier.align(Alignment.BottomEnd).padding(5.dp)
                .background(Color.Black.copy(alpha = .68f), RoundedCornerShape(5.dp)).padding(horizontal = 5.dp, vertical = 1.dp))
        }
    }
}

@Composable
fun PageHeading(title: String, subtitle: String, eyebrow: String = "知录空间") {
    Column(Modifier.fillMaxWidth().padding(top = 22.dp, bottom = 18.dp)) {
        Text(eyebrow, style = MaterialTheme.typography.labelMedium, color = Forest)
        Spacer(Modifier.height(5.dp))
        Text(title, style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(5.dp))
        Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Muted)
    }
}

@Composable
fun SectionHeading(title: String, caption: String? = null) {
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        caption?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Muted) }
    }
}

@Composable
fun SoftPanel(modifier: Modifier = Modifier, color: Color = Color.White, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier, color = color, shape = RoundedCornerShape(20.dp), border = BorderStroke(1.dp, SoftOutline)) {
        Column(Modifier.padding(16.dp), content = content)
    }
}

@Composable
fun LearningEmptyState(
    title: String, subtitle: String, modifier: Modifier = Modifier,
    @DrawableRes illustration: Int = R.drawable.illustration_reading, action: (@Composable () -> Unit)? = null,
) {
    Column(modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        AsyncImage(model = illustration, contentDescription = null,
            modifier = Modifier.size(180.dp, 140.dp), contentScale = ContentScale.Fit)
        Spacer(Modifier.height(16.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Muted, textAlign = TextAlign.Center)
        action?.let { Spacer(Modifier.height(20.dp)); it() }
    }
}

@Composable
fun TinyTag(text: String, color: Color = Forest, background: Color = Mint) {
    Text(text, style = MaterialTheme.typography.labelSmall, color = color,
        modifier = Modifier.background(background, RoundedCornerShape(6.dp)).padding(horizontal = 7.dp, vertical = 3.dp))
}
