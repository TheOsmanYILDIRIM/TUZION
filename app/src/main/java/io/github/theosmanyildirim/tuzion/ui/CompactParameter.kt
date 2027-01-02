package io.github.theosmanyildirim.tuzion.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/** A thin visual track on the standard Material slider; no reduced touch target,
 * pointer interception, value rounding or change to the commit semantics. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CompactParameter(label:String, display:String, value:Float, range:ClosedFloatingPointRange<Float>,
    enabled:Boolean, onChange:(Float)->Unit, onCommit:(()->Unit)?=null) {
    val ink=MaterialTheme.colorScheme.onSurface
    val accent=MaterialTheme.colorScheme.primary
    val rail=MaterialTheme.colorScheme.outline.copy(alpha=if(enabled) .40f else .18f)
    val active=if(enabled) accent else accent.copy(alpha=.38f)
    val rtl=LocalLayoutDirection.current==LayoutDirection.Rtl
    Row(Modifier.fillMaxWidth(), verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        Text(label,modifier=Modifier.weight(1f),style=MaterialTheme.typography.labelMedium,
            color=ink,maxLines=2,overflow=TextOverflow.Ellipsis)
        Text(display,style=MaterialTheme.typography.labelMedium,color=accent,maxLines=1)
    }
    Slider(value=value,onValueChange=onChange,onValueChangeFinished=onCommit,enabled=enabled,valueRange=range,
        modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).semantics { contentDescription=label },
        thumb={ Box(Modifier.size(14.dp).background(active,CircleShape)) },
        track={ state ->
            Canvas(Modifier.fillMaxWidth().height(4.dp)) {
                val r=((state.value-range.start)/(range.endInclusive-range.start)).coerceIn(0f,1f)
                val start=if(rtl)size.width else 0f
                val end=if(rtl)size.width*(1-r) else size.width*r
                drawLine(rail,Offset(0f,size.height/2),Offset(size.width,size.height/2),size.height,StrokeCap.Round)
                if(r>0f)drawLine(active,Offset(start,size.height/2),Offset(end,size.height/2),size.height,StrokeCap.Round)
            }
        })
}
