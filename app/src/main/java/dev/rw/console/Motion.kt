package dev.rw.console

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.flow.first

internal const val QUICK_MOTION=150
internal const val ENTRY_MOTION=210
internal val calmEasing=CubicBezierEasing(.2f,.0f,.0f,1f)
internal val softMotion=CubicBezierEasing(.42f,0f,.24f,1f)
internal const val TAB_MOTION=300
internal val tabEaseOut=CubicBezierEasing(0f,0f,.58f,1f)

internal fun tabSlideDirection(previous:Int,current:Int):Int=current.compareTo(previous)

/** Two real pages slide together; a nonadjacent selection never visits intermediate tabs. */
@Composable internal fun <T> SlidingTabs(
    target:T,index:(T)->Int,animate:Boolean,modifier:Modifier=Modifier,
    content:@Composable (T,Boolean)->Unit
) {
    val transition=updateTransition(target,label="tab pages")
    SharedSlidingTabs(transition,index,animate,modifier,content)
}

@Composable internal fun <T> SharedSlidingTabs(
    transition:Transition<T>,index:(T)->Int,animate:Boolean,modifier:Modifier=Modifier,
    content:@Composable (T,Boolean)->Unit
) {
    transition.AnimatedContent(
        modifier=modifier.clipToBounds(),
        transitionSpec={
            if(!animate)EnterTransition.None togetherWith ExitTransition.None
            else {
                val direction=tabSlideDirection(index(initialState),index(targetState))
                val spec=tween<IntOffset>(TAB_MOTION,easing=tabEaseOut)
                slideInHorizontally(spec){it*direction} togetherWith slideOutHorizontally(spec){-it*direction}
            }
        }
    ) { page ->
        val active=page==transition.targetState
        Box(Modifier.fillMaxSize().testTag("tab-page-$page").graphicsLayer()) {
            // Previous root page is only present for the visible slide, never actionable.
            Box(Modifier.fillMaxSize().then(if(active)Modifier else Modifier
                .clearAndSetSemantics {}
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while(true)awaitPointerEvent(PointerEventPass.Initial).changes.forEach {it.consume()}
                    }
                })) { content(page,active) }
        }
    }
}

internal data class TabRequest<T>(val intended:T,val select:(T)->Unit)

/** Coalesce rapid presses to the latest destination rather than start a third overlapping page. */
@Composable internal fun <T:Any> rememberTabRequest(
    transition:Transition<T>,current:()->T,animate:Boolean,root:Boolean,commit:(T)->Unit
):TabRequest<T> {
    var pending by remember { mutableStateOf<T?>(null) }
    val latestCurrent by rememberUpdatedState(current)
    val latestCommit by rememberUpdatedState(commit)
    fun idle()=transition.currentState==transition.targetState && !transition.isRunning && latestCurrent()==transition.targetState
    LaunchedEffect(pending,root,animate) {
        val next=pending ?: return@LaunchedEffect
        if(!root || !animate) {pending=null;return@LaunchedEffect}
        snapshotFlow {idle()}.first {it}
        pending=null
        if(latestCurrent()!=next)latestCommit(next)
    }
    return TabRequest(pending ?: current()) {next ->
        if(!animate || !root || idle()) {pending=null;commit(next)}
        else pending=next
    }
}

@Composable internal fun EnterScreen(route:Any,modifier:Modifier=Modifier,content:@Composable ()->Unit)=key(route) {
    val progress=remember { Animatable(0f) }
    LaunchedEffect(Unit) { progress.animateTo(1f,tween(ENTRY_MOTION,easing=calmEasing)) }
    Box(modifier.clipToBounds()) {
        Box(Modifier.fillMaxSize().graphicsLayer {
            alpha=.35f+.65f*progress.value
            translationY=8.dp.toPx()*(1f-progress.value)
        }) { content() }
    }
}

@Composable internal fun MenuChevron(expanded:Boolean) {
    val rotation by animateFloatAsState(if(expanded)180f else 0f,tween(QUICK_MOTION,easing=calmEasing),label="menu chevron")
    Icon(Icons.Outlined.ArrowDropDown,null,modifier=Modifier.rotate(rotation))
}

@Composable internal fun LoadingCards() {
    Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        repeat(3) {
            GroupSurface(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.fillMaxWidth(.45f).height(18.dp).background(palette.surfaceVariant,RoundedCornerShape(6.dp)))
                    Box(Modifier.fillMaxWidth(.8f).height(13.dp).background(palette.surfaceVariant,RoundedCornerShape(6.dp)))
                }
            }
        }
        Small(tr("Загрузка данных…","Loading data…"))
    }
}
