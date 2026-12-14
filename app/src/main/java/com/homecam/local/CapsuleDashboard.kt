package com.homecam.local

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.Locale

// Presentation data only. Never pass credentials, URLs, raw reports or camera IDs.
internal enum class CapsuleStageState { PENDING, ACTIVE, COMPLETE, FAILED }
internal data class CapsuleUiStage(val label:String,val detail:String,val state:CapsuleStageState)
internal data class CapsuleUiCamera(val name:String,val linked:Boolean)
internal data class CapsuleUiOperation(
    val title:String="Ready to back up",
    val elapsedMs:Long?=null,
    val transferred:Long?=null,
    val total:Long?=null,
    val running:Boolean=false
)
internal data class CapsuleDashboardState(
    val cameras:List<CapsuleUiCamera> = emptyList(),
    val selected:Int=0,
    val operation:CapsuleUiOperation=CapsuleUiOperation(),
    val stages:List<CapsuleUiStage> = emptyList(),
    val status:String="Not connected",
    val busy:Boolean=false,
    val canFetch:Boolean=false,
    val canUploadSaved:Boolean=false,
    val canApprovePlayback:Boolean=false
)
internal fun capsuleUiProgress(bytes:Long?,total:Long?):Float? =
    if(bytes==null||total==null||bytes<0||total<=0||bytes>total)null else (bytes.toDouble()/total).toFloat()

@Composable
internal fun MiCamComposeTheme(dark:Boolean=isSystemInDarkTheme(),content:@Composable ()->Unit){
    val colors=if(dark) darkColorScheme(
        primary=Color(0xff83b8ff),background=Color(0xff101216),surface=Color(0xff191c22),
        surfaceVariant=Color(0xff242933),onSurface=Color(0xffeff2f7)
    )else lightColorScheme(
        primary=Color(0xff0065d8),background=Color(0xfff5f6f9),surface=Color.White,
        surfaceVariant=Color(0xffe9edf4),onSurface=Color(0xff151a22)
    )
    MaterialTheme(colorScheme=colors,shapes=Shapes(medium=RoundedCornerShape(16.dp),large=RoundedCornerShape(22.dp)),content=content)
}
private fun uiMb(bytes:Long)=String.format(Locale.ROOT,"%.2f MB",bytes/1000000.0)
private fun uiSeconds(ms:Long)=String.format(Locale.ROOT,"%.1f s",ms/1000.0)

/** Stateless Compose screen; callbacks are provided by the native transfer owner.
 * Native host supplies measured state. No network or work starts during composition.
 */
@Composable
internal fun CapsuleDashboard(
    state:CapsuleDashboardState,
    onCamera:(Int)->Unit,
    onFresh:()->Unit,
    onWlan:()->Unit,
    onSaved:()->Unit,
    onApprove:()->Unit,
    onSetup:()->Unit,
    onClose:()->Unit
){
    MiCamComposeTheme {
        Surface(modifier=Modifier.fillMaxSize(),color=MaterialTheme.colorScheme.background){
            Column(Modifier.fillMaxSize().safeDrawingPadding()){
                Row(Modifier.fillMaxWidth().padding(start=20.dp,end=12.dp,top=12.dp,bottom=8.dp),verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f)){
                        Text("Time Capsule",style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.Bold)
                        Text("${state.cameras.count{it.linked}}/${state.cameras.size} cameras linked",style=MaterialTheme.typography.bodyMedium)
                    }
                    TextButton(onClick=onSetup,enabled=!state.busy){Text("Setup")}
                    TextButton(onClick=onClose){Text(if(state.busy)"Stop" else "Close")}
                }
                HorizontalDivider()
                LazyColumn(
                    modifier=Modifier.weight(1f).fillMaxWidth(),
                    contentPadding=PaddingValues(20.dp),
                    verticalArrangement=Arrangement.spacedBy(16.dp)
                ){
                    item {
                        Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                            Text("Camera",style=MaterialTheme.typography.labelLarge)
                            state.cameras.forEachIndexed{index,camera->
                                FilterChip(selected=state.selected==index,onClick={onCamera(index)},enabled=!state.busy,
                                    label={Text(camera.name+if(camera.linked)" · Linked" else " · Not linked")})
                            }
                        }
                    }
                    item { CapsuleOperationCard(state.operation) }
                    item {
                        Card(Modifier.fillMaxWidth()){
                            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                                Text(state.status,style=MaterialTheme.typography.bodyMedium)
                                Button(onClick=onFresh,enabled=state.canFetch&&!state.busy,modifier=Modifier.fillMaxWidth()){Text("Test one fresh camera clip")}
                                OutlinedButton(onClick=onWlan,enabled=state.canFetch&&!state.busy,modifier=Modifier.fillMaxWidth()){Text("Start WLAN backup")}
                                OutlinedButton(onClick=onSaved,enabled=state.canUploadSaved&&!state.busy,modifier=Modifier.fillMaxWidth()){Text("Back up saved originals")}
                                TextButton(onClick=onApprove,enabled=state.canApprovePlayback&&!state.busy,modifier=Modifier.fillMaxWidth()){Text("Confirm test video plays")}
                                Text("Verified originals are removed after playback approval. Failed or uncertain uploads are retained. Keep this screen open during backup.",
                                    style=MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    item {
                        Text("Transfer trace",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold)
                    }
                    if(state.stages.isEmpty()){
                        item { Text("No transfers in this session. Run a fresh camera test to begin.",style=MaterialTheme.typography.bodyMedium) }
                    }else items(state.stages){stage-> CapsuleStageRow(stage) }
                }
            }
        }
    }
}
@Composable
private fun CapsuleOperationCard(operation:CapsuleUiOperation){
    Card(Modifier.fillMaxWidth(),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surface)){
        Column(Modifier.padding(20.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
            Text("Current operation",style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.onSurfaceVariant)
            Text(operation.title,style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold)
            val bytes=operation.transferred
            val elapsed=operation.elapsedMs
            val rate=if(bytes!=null&&bytes>=0&&elapsed!=null&&elapsed>0) (bytes.toDouble()*1000/elapsed).toLong() else null
            if(rate!=null)Text(uiMb(rate)+"/s",style=MaterialTheme.typography.headlineLarge,fontWeight=FontWeight.Bold)
            val fraction=capsuleUiProgress(bytes,operation.total)
            if(operation.running){
                if(fraction!=null)LinearProgressIndicator(progress={fraction},modifier=Modifier.fillMaxWidth().height(8.dp))
                else LinearProgressIndicator(modifier=Modifier.fillMaxWidth().height(8.dp))
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                Text(if(bytes!=null&&operation.total!=null)uiMb(bytes)+" / "+uiMb(operation.total) else if(bytes!=null)uiMb(bytes) else if(operation.running)"Waiting for measured bytes" else "No active transfer",
                    style=MaterialTheme.typography.bodySmall)
                if(elapsed!=null)Text(uiSeconds(elapsed),style=MaterialTheme.typography.bodySmall)
            }
        }
    }
}
@Composable
private fun CapsuleStageRow(stage:CapsuleUiStage){
    val (mark,color)=when(stage.state){
        CapsuleStageState.PENDING->"○" to MaterialTheme.colorScheme.onSurfaceVariant
        CapsuleStageState.ACTIVE->"●" to MaterialTheme.colorScheme.primary
        CapsuleStageState.COMPLETE->"✓" to MaterialTheme.colorScheme.tertiary
        CapsuleStageState.FAILED->"!" to MaterialTheme.colorScheme.error
    }
    Row(Modifier.fillMaxWidth().padding(vertical=3.dp),verticalAlignment=Alignment.Top,horizontalArrangement=Arrangement.spacedBy(12.dp)){
        Text(mark,color=color,style=MaterialTheme.typography.titleLarge,modifier=Modifier.width(24.dp))
        Column(Modifier.weight(1f)){
            Text(stage.label,style=MaterialTheme.typography.titleSmall,fontWeight=FontWeight.SemiBold)
            Text(stage.state.name.lowercase().replaceFirstChar{it.uppercase()}+" · "+stage.detail,style=MaterialTheme.typography.bodyMedium)
        }
    }
}
