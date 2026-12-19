package app.easymusic.android

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.*
import androidx.compose.foundation.text.KeyboardOptions

// 以封面下半部为主，按色相投票，降低灰色、暗部和高光的权重。
fun coverTone(image:ImageBitmap):Color? {
    val bitmap=image.asAndroidBitmap()
    val bins=FloatArray(24)
    val rgb=Array(24){FloatArray(3)}
    for(y in 0 until 32) for(x in 0 until 32){
        val c=Color(bitmap.getPixel(bitmap.width*x/32,bitmap.height*y/32))
        val hi=maxOf(c.red,c.green,c.blue)
        val lo=minOf(c.red,c.green,c.blue)
        if(hi<.14f||hi-lo<.055f)continue
        val hsv=FloatArray(3)
        android.graphics.Color.colorToHSV(c.toArgb(),hsv)
        val i=(hsv[0]/15).toInt()%24
        val w=(hi-lo)*(.5f+y/32f)
        bins[i]+=w
        rgb[i][0]+=c.red*w
        rgb[i][1]+=c.green*w
        rgb[i][2]+=c.blue*w
    }
    val best=bins.indices.maxBy{bins[it]}
    if(bins[best]<1f)return null
    val values=rgb[best]
    val factor=.47f/values.max()
    var result=Color(.055f+values[0]*factor,.055f+values[1]*factor,.055f+values[2]*factor)
    while(result.luminance()>.085f)result=lerp(result,Color.Black,.07f)
    return lerp(result,Color(0xff464950),.32f)
}

// 样板按字符等分每行时长，依据实际字形边界绘制高亮，支持换行。
@Composable fun Karaoke(text:String,progress:Float,accent:Color,modifier:Modifier=Modifier,size:Int=18,normal:Color=Color.White,centered:Boolean=false){
    var layout by remember(text){mutableStateOf<TextLayoutResult?>(null)}
    val position by androidx.compose.animation.core.animateFloatAsState(progress,
        androidx.compose.animation.core.tween(90,easing=androidx.compose.animation.core.LinearEasing),label="字内进度")
    Text(text,modifier.graphicsLayer{compositingStrategy=CompositingStrategy.Offscreen}.drawWithContent{
        drawContent()
        val l=layout ?: return@drawWithContent
        val p=position.coerceIn(0f,.99999f)*text.length
        val i=p.toInt()
        val box=l.getBoundingBox(i)
        val row=l.getLineForOffset(i)
        val top=l.getLineTop(row)
        val right=box.left+box.width*(p-i)
        if(row>0) clipRect(bottom=top){drawRect(accent,blendMode=BlendMode.SrcIn)}
        clipRect(top=top,right=right,bottom=l.getLineBottom(row)){drawRect(accent,blendMode=BlendMode.SrcIn)}
    },textAlign=if(centered)androidx.compose.ui.text.style.TextAlign.Center else androidx.compose.ui.text.style.TextAlign.Start,onTextLayout={layout=it},fontSize=size.sp,lineHeight=(size+8).sp,color=normal,fontWeight=FontWeight.Bold)
}

val demoHosts = listOf("https://demo.example", "https://studio.example")

@Composable fun DemoLogin(art:List<ImageBitmap>,onLogin:(String,String)->Unit){
    var host by remember{mutableStateOf("")}
    var account by remember{mutableStateOf("")}
    var secret by remember{mutableStateOf("")}
    var error by remember{mutableStateOf("")}
    val rounded=RoundedCornerShape(14.dp)
    Surface(Modifier.fillMaxSize(),color=MaterialTheme.colorScheme.background){
        Column(Modifier.safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp)){
            Spacer(Modifier.height(28.dp))
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                listOf(4,5,6).forEach{Image(art[it],null,Modifier.weight(1f).aspectRatio(1f).clip(rounded))}
            }
            Spacer(Modifier.height(28.dp))
            Text("登录音乐服务器",fontSize=25.sp,fontWeight=FontWeight.SemiBold)
            Text("离线样板，仅使用演示账号。请勿输入真实密码。",Modifier.padding(vertical=12.dp),fontSize=13.sp)
            OutlinedTextField(host,{host=it;error=""},Modifier.fillMaxWidth(),singleLine=true,label={Text("后台地址")},placeholder={Text("https://demo.example")},shape=rounded,colors=OutlinedTextFieldDefaults.colors(unfocusedBorderColor=MaterialTheme.colorScheme.outline.copy(.42f)),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Uri))
            OutlinedTextField(account,{account=it;error=""},Modifier.fillMaxWidth(),singleLine=true,label={Text("账号")},shape=rounded,colors=OutlinedTextFieldDefaults.colors(unfocusedBorderColor=MaterialTheme.colorScheme.outline.copy(.42f)))
            OutlinedTextField(secret,{secret=it;error=""},Modifier.fillMaxWidth(),singleLine=true,label={Text("密码")},shape=rounded,visualTransformation=PasswordVisualTransformation(),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password))
            Text(error,Modifier.fillMaxWidth().padding(top=5.dp).heightIn(min=22.dp),fontSize=13.sp,color=MaterialTheme.colorScheme.error)
            Spacer(Modifier.height(6.dp))
            Button({
                error=when{
                    host.isBlank()||account.isBlank()||secret.isBlank()->"请填写后台地址、账号和密码"
                    host.trim().trimEnd('/') !in demoHosts->"无法连接此后台，请使用演示地址"
                    account.trim()!="demo"||secret!="demo"->"演示账号或密码不正确"
                    else->{secret="";onLogin(host.trim().trimEnd('/'),account.trim());""}
                }
            },Modifier.fillMaxWidth().height(54.dp),shape=RoundedCornerShape(27.dp)){Text("登录")}
            Row(Modifier.fillMaxWidth()){
                demoHosts.forEachIndexed { index, address ->
                    TextButton({
                        host=address
                        account="demo"
                        secret="demo"
                        error=""
                    },Modifier.weight(1f)){Text(if(index==0)"演示后台 A" else "演示后台 B")}
                }
            }
        }
    }
}
