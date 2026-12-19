package app.easymusic.android

import android.os.Bundle
import androidx.compose.foundation.pager.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.graphics.drawscope.*

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.draw.blur
import androidx.compose.ui.focus.*
import androidx.compose.ui.draw.drawWithContent
import kotlinx.coroutines.launch
import androidx.compose.animation.*
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.zIndex
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import kotlin.math.abs
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlinx.coroutines.delay

val titles = listOf("风吹过黄昏","月下航行","晴天来信","慢速唱片","在夏天结束以前再去看一次海","绿色回声","星期天的太阳","末班电车","春日邮局","午夜独奏","回旋","一路向南","山海之间")
val singers = listOf("林夏","远岸乐队","白屿","南方电台","岸边的吉他手","青苔","夏禾","霓虹列车","叶子","蓝调四重奏","黑胶计划","七号公路","寻山")
val words = listOf("风把晚霞留在了肩上","月光摇晃着小小的帆","穿过山野寄来的信","让唱针再多停留一秒","海风穿过旧琴弦","林间的水声忽远忽近","日光落在你的眼睛","末班车驶过雨夜","把春天装进信封","夜色从铜管里流出","回旋到最初的起点","公路在天边转弯","山的背后是另一片海")
val tabs = listOf("首页","刷歌","曲库","我的")
val normal = listOf(R.drawable.home_light,R.drawable.explore_light,R.drawable.album_light,R.drawable.person_light)
val solid = listOf(R.drawable.home_materialicons,R.drawable.explore_materialicons,R.drawable.album_materialicons,R.drawable.person_materialicons)
class MainActivity:ComponentActivity(){
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val sheet = BitmapFactory.decodeResource(resources,R.drawable.art)
        val n = sheet.width/2
        val art = List(4){Bitmap.createBitmap(sheet,it%2*n+3,it/2*n+3,n-6,n-6).asImageBitmap()}
        val extra=BitmapFactory.decodeResource(resources,R.drawable.records)
        val cell=minOf(extra.width,extra.height)/3
        val covers=art+List(9){Bitmap.createBitmap(extra,it%3*cell+4,it/3*cell+4,cell-8,cell-8).asImageBitmap()}
        setContent { Sample(covers,getPreferences(MODE_PRIVATE)){dim->
            val style=if(dim) SystemBarStyle.dark(0) else SystemBarStyle.light(0,0)
            enableEdgeToEdge(style,style)
        } }
    }
}
@Composable fun Action(icon:ImageVector,label:String,click:()->Unit){
    IconButton(onClick=click){ Icon(icon,label) }
}
@Composable fun Heading(str:String){
    Text(str,Modifier.padding(vertical=12.dp),fontSize=18.sp,fontWeight=FontWeight.Medium)
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable fun Sample(art:List<ImageBitmap>,snapshots:android.content.SharedPreferences,bars:(Boolean)->Unit){
    var loginForm by rememberSaveable{mutableStateOf(true)}
    var logout by remember{mutableStateOf(false)}
    var bilingual by rememberSaveable{mutableStateOf(false)}
    var centered by rememberSaveable{mutableStateOf(false)}
    var fontStep by rememberSaveable{mutableIntStateOf(1)}
    val fontSize=listOf(16,18,20,22)[fontStep]
    var offsets by rememberSaveable{mutableStateOf(IntArray(titles.size))}
    var member by rememberSaveable{mutableStateOf("")}
    val palette=remember(art){art.map(::coverTone)}
    var repeatOne by rememberSaveable{mutableStateOf(false)}
    var quality by rememberSaveable{mutableStateOf("标准")}
    var sheet by remember{mutableStateOf("")}
    var lyricStyle by rememberSaveable{mutableStateOf("跟随播放器")}
    var effect by rememberSaveable{mutableStateOf("关闭")}
    var listening by rememberSaveable{mutableStateOf("默认模式")}
    val lightLyrics=lyricStyle=="浅色轻盈"
    val lyricInk=if(lightLyrics)Color(0xff202124) else Color.White
    var karaoke by rememberSaveable{mutableStateOf(true)}
    var feed by rememberSaveable{mutableStateOf(false)}
    val pages=rememberPagerState(initialPage=1){3}
    val jobs=rememberCoroutineScope()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var page by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var dark by rememberSaveable { mutableStateOf(false) }
    var song by rememberSaveable { mutableIntStateOf(0) }
    var playing by rememberSaveable { mutableStateOf(false) }
    var pos by rememberSaveable { mutableFloatStateOf(64f) }
    var likes by rememberSaveable { mutableIntStateOf(2) }
    var saved by rememberSaveable { mutableIntStateOf(1) }
    var offline by rememberSaveable { mutableStateOf(false) }
    var server by rememberSaveable { mutableStateOf("") }
    var feedback by remember { mutableStateOf("") }
    var hintSeen by rememberSaveable { mutableStateOf(false) }
    var channel by rememberSaveable{mutableIntStateOf(0)}
    var mode by rememberSaveable{mutableIntStateOf(0)}
    var rotate by rememberSaveable{mutableIntStateOf(0)}
    val homeScroll=rememberScrollState()
    val libraryScroll=rememberScrollState()
    val profileScroll=rememberScrollState()
    LaunchedEffect(feedback){if(feedback!=""){delay(2100);feedback=""}}
    val playlists=listOf("通勤路上","夜晚听")
    var masks by rememberSaveable { mutableStateOf(intArrayOf(0,0)) }
    var target by remember { mutableIntStateOf(0) }
    fun addToPlaylist(index:Int){
        target=index
        sheet="添加到歌单"
    }
    // 只记录演示后台的合成队列，冷启动需重新选择后台，不恢复会话。
    var orderIds by rememberSaveable { mutableStateOf(titles.indices.toList().toIntArray()) }
    fun queueKey(host:String)="queue-${demoHosts.indexOf(host)}"
    fun rememberQueue(){
        if(server in demoHosts){
            val snapshot=QueueSnapshot(song,(pos*1000).toInt(),orderIds).encode()
            snapshots.edit().putString(queueKey(server),snapshot).apply()
        }
    }
    fun enter(host:String,account:String){
        val index=demoHosts.indexOf(host)
        val seed=if(index==0) titles.indices.toList() else titles.indices.reversed().toList()
        val data=QueueSnapshot.decode(snapshots.getString(queueKey(host),null),titles.indices)
        server=host
        member=account
        loginForm=false
        playing=false
        orderIds=seed.toIntArray()
        song=seed.first()
        pos=0f
        saved=1 shl song
        if(data!=null){
            song=data.song
            pos=data.positionMs/1000f
            orderIds=data.order
            feedback="已恢复播放队列 · 点播放继续"
        }
    }
    LaunchedEffect(server,song,orderIds,playing,pos.toInt()){rememberQueue()}
    fun signOut(){
        rememberQueue()
        playing=false
        jobs.launch{profileScroll.scrollTo(0);homeScroll.scrollTo(0);libraryScroll.scrollTo(0)}
        member="";loginForm=false;logout=false;query="";offsets=IntArray(titles.size);bilingual=false
        server="";channel=0;mode=0;rotate=0;feedback=""
        masks=intArrayOf(0,0)
        tab=0
        page=""
        offline=false
        likes=2
        saved=1
        song=0
        pos=64f
    }
    var full by rememberSaveable { mutableStateOf(false) }
    fun closePlayer(){
        full=false
        feed=false
    }
    var queue by rememberSaveable { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    val motion=remember { Animatable(if(full) 1f else 0f) }
    var pull by remember { mutableStateOf<Float?>(null) }
    val fraction=(pull ?: motion.value).coerceIn(0f,1f)
    fun phase(begin:Float,end:Float)=((fraction-begin)/(end-begin)).coerceIn(0f,1f)
    val coverSide=52.dp
    var horizontal by remember { mutableFloatStateOf(0f) }


    var height by remember { mutableIntStateOf(1) }
    var width by remember { mutableIntStateOf(1) }
    val swipe=rememberDraggableState { dy ->
        pull=((pull ?: motion.value)-dy/(height*.62f)).coerceIn(0f,1f)
    }
    val expand=Modifier.draggable(swipe,Orientation.Vertical,
        onDragStarted={motion.stop();pull=motion.value},
        onDragStopped={speed->
            val current=pull ?: motion.value
            motion.snapTo(current)
            full=if(abs(speed)>height*.45f) speed<0 else current>.5f
            if(!full) feed=false
            pull=null
        })
    LaunchedEffect(full,pull==null){
        if(pull==null){
            val remain=if(full)1f-motion.value else motion.value
            motion.animateTo(if(full)1f else 0f,tween(100+(remain*if(full)215 else 175).toInt(),easing=FastOutSlowInEasing))
            if(!full) pages.scrollToPage(1)
        }
    }
    LaunchedEffect(fraction>.28f,dark,lightLyrics,pages.currentPage){
        bars(if(fraction>.28f) !(lightLyrics && pages.currentPage==2) else dark)
    }
    val green = if(dark) Color(0xff65e7ab) else Color(0xff007a50)
    val scheme = if(dark) darkColorScheme(primary=green,surfaceContainerHigh=Color(0xff272a2d),surfaceVariant=Color(0xff363a3c),onSurfaceVariant=Color(0xffc5c9cb),secondaryContainer=Color(0xff434649),onSecondaryContainer=Color.White,background=Color(0xff151718),surface=Color(0xff202223))
        else lightColorScheme(primary=green,surfaceContainerHigh=Color.White,surfaceVariant=Color(0xffe7eaed),outline=Color(0xff74787b),onSurfaceVariant=Color(0xff55595b),secondaryContainer=Color(0xffdde2e5),onSecondaryContainer=Color.Black,background=Color(0xfff5f7f9),surface=Color.White,onBackground=Color(0xff171717))
    val muted = if(dark) Color(0xffbfc5ca) else Color(0xff646464)
    fun isDownloaded(i:Int) = saved and (1 shl i)!=0
    fun available(i:Int) = !offline || isDownloaded(i)
    fun start(i:Int){
        if(!available(i)){notice="此曲目未下载，联网后可播放";return}
        if(i !in orderIds) orderIds=orderIds+i
        song=i; pos=0f; playing=true; queue=false
    }
    fun adjacent(step:Int):Int{
        val at=orderIds.indexOf(song)
        return (1..orderIds.size).map{orderIds[(at+step*it+orderIds.size)%orderIds.size]}
            .firstOrNull{available(it)} ?: song
    }
    fun toggle(){if(available(song)) playing=!playing else notice="当前离线，请选择已下载曲目"}
    fun back(){when{
        queue->queue=false
        full && pages.currentPage!=1->jobs.launch{pages.animateScrollToPage(1)}
        full->closePlayer()
        else->{page="";query=""}
    }}
    BackHandler(queue||full||page!=""){back()}
    LaunchedEffect(playing,song){
        var last=android.os.SystemClock.elapsedRealtime()
        while(playing){
            delay(90)
            val now=android.os.SystemClock.elapsedRealtime()
            pos+=(now-last)/1000f
            last=now
            if(pos>=240){
                pos=0f
                if(repeatOne) playing=true else if(feed){
                        val next=(1..titles.size).map{(song+it)%titles.size}.firstOrNull{available(it)}
                        if(next!=null)start(next) else playing=false
                }else playing=false
            }
        }
    }
    val verse = listOf(words[song],"沿着昨天走过的路","我听见你轻声地唱","在每一个平凡的日子里",
        "街角的灯一盏一盏亮","路过那扇开着的窗","旧时光慢慢在发烫","有一封信还在路上",
        "等到最后一班车离站","我们再慢一点回家",words[song],"你把远方说成了故乡",
        "让微风替我捎去晚安","月亮越过那道矮墙","那年夏天的模样","还留在泛黄的相框",
        "把口袋里的星光分你一半","明天我们去看海吧","听潮声从很远的地方","轻轻地回答")
    val lines=verse+verse
    val lyricTime=(pos+offsets[song]/10f).coerceIn(0f,239.99f)
    val line = (lyricTime.toInt()/6).coerceIn(lines.indices)
    @Composable fun Heart(i:Int){
        val flag=1 shl i
        val yes=likes and flag!=0
        val pulse=remember{Animatable(1f)}
        LaunchedEffect(yes){if(yes){pulse.snapTo(.86f);pulse.animateTo(1f,spring(.32f,500f))}}
        IconButton({likes=likes xor flag},Modifier.scale(pulse.value)){
            Icon(if(yes) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                if(yes)"取消收藏" else "收藏",tint=if(yes) Color(0xff00c878) else LocalContentColor.current)
        }
    }
    @Composable fun Media(id:Int,name:String,size:Int=26,action:()->Unit){
        IconButton(action,Modifier.size(maxOf(48,size).dp)){
            Crossfade(id,animationSpec=tween(130),label="媒体按钮"){Icon(painterResource(it),name,Modifier.size(size.dp))}
        }
    }
    @Composable fun Play(size:Int=28){
        Media(if(playing) R.drawable.pause_round else R.drawable.play_arrow_round,
            if(playing)"暂停" else "播放",size){toggle()}
    }
    @Composable fun Track(i:Int){
        Row(Modifier.fillMaxWidth().clickable{start(i)}.padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically){
            Image(art[i],null,Modifier.size(52.dp).clip(RoundedCornerShape(8.dp)))
            Column(Modifier.weight(1f).padding(horizontal=12.dp)){
                Text(titles[i],maxLines=1,overflow=TextOverflow.Ellipsis,color=if(song==i) green else LocalContentColor.current,fontWeight=FontWeight.Medium)
                Text(singers[i]+if(!available(i))" · 离线不可播" else if(isDownloaded(i))" · 已下载" else "",color=muted,fontSize=13.sp)
            }
            Heart(i)
            Action(Icons.Default.Add,"添加到歌单"){addToPlaylist(i)}
        }
    }
    val switchTrack=Modifier.draggable(rememberDraggableState{horizontal+=it},Orientation.Horizontal,
        onDragStarted={horizontal=0f},onDragStopped={v->
            if(abs(horizontal)>width*.17f || abs(v)>width)
                start(adjacent(if(horizontal<0)1 else -1))
        })
    val playerSurface=if(dark)scheme.surface else Color(0xff202223)
    val base by animateColorAsState(palette[song] ?: playerSurface,tween(360),label="封面取色")
    val accent=Color(0xff78baff)
    val wordProgress=lyricTime/6f-line
    var feedDrag by remember{mutableFloatStateOf(0f)}
    var direction by remember{mutableIntStateOf(1)}
    var settling by remember{mutableStateOf(false)}
    val coverOffset by animateFloatAsState(if(settling)0f else feedDrag,
        if(settling)spring(.86f,300f) else snap(),label="刷歌跟手")
    val feedSwipe=Modifier.draggable(rememberDraggableState{feedDrag=(feedDrag+it).coerceIn(-height*.6f,height*.6f)},Orientation.Vertical,
        onDragStarted={settling=false;feedDrag=0f},onDragStopped={v->
            if(abs(feedDrag)>height*.09f||abs(v)>height*.45f){
                direction=if(feedDrag<0)1 else -1
                val options=(1..titles.size).map{(song+it*direction+titles.size)%titles.size}.filter{available(it)&&it!=song}
                val next=when(listening){
                    "探索模式"->options.firstOrNull{likes and (1 shl it)==0}
                    "熟悉模式"->options.firstOrNull{likes and (1 shl it)!=0}
                    else->null
                }?:options.firstOrNull()
                if(next==null||next==song)notice="没有更多可播放的歌曲" else start(next)
            }
            settling=true;feedDrag=0f
        })
    @Composable fun PlayerTop(){
        Row(Modifier.statusBarsPadding().fillMaxWidth().padding(horizontal=8.dp),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
            Action(Icons.Default.KeyboardArrowDown,"收起播放器"){closePlayer()}
            Row(verticalAlignment=Alignment.CenterVertically){
                repeat(3){index->
                    val w by animateDpAsState(if(pages.currentPage==index)14.dp else 5.dp,label="页面")
                    Box(Modifier.padding(horizontal=2.dp).size(w,4.dp).background(LocalContentColor.current.copy(if(pages.currentPage==index)1f else .45f),RoundedCornerShape(50)))
                }
            }
            Media(R.drawable.widgets_light,"听歌模式",24){sheet="听歌模式"}
        }
    }
    MaterialTheme(colorScheme=scheme){
        if(member.isEmpty()){
            if(loginForm){
                BackHandler{loginForm=false}
                DemoLogin(art,::enter)
            }else{
                Surface(Modifier.fillMaxSize(),color=scheme.background){
                    Column(Modifier.safeDrawingPadding().padding(horizontal=16.dp,vertical=12.dp)){
                        Text("我的",fontSize=22.sp,fontWeight=FontWeight.SemiBold)
                        AccountCard(member,server,art[2]){tab=3;loginForm=true}
                        Spacer(Modifier.height(16.dp))
                        Text("登录后查看收藏、歌单和离线下载",color=muted)
                    }
                }
            }
            return@MaterialTheme
        }
        Box(Modifier.fillMaxSize().onGloballyPositioned{width=it.size.width;height=it.size.height}){
        if(fraction>0f){

            // 播放器只绘制一层封面。背景从底栏向上铺开，控件在最后一段入场。

            val details=phase(.16f,.82f)
            val controls=phase(.34f,.96f)
            Box(Modifier.zIndex(2f).graphicsLayer{translationY=height*(1f-fraction);alpha=controls}){
                CompositionLocalProvider(LocalContentColor provides (if(pages.currentPage==2)lyricInk else Color.White)){PlayerTop()}
            }
            Surface(color=Color.Transparent,contentColor=Color.White,modifier=Modifier.fillMaxSize().zIndex(1f).graphicsLayer{translationY=size.height*(1f-fraction);clip=true}){
                val side=kotlin.math.abs(pages.currentPage+pages.currentPageOffsetFraction-1f).coerceIn(0f,1f)
                Box(Modifier.fillMaxSize().background(base)){
                    Crossfade(song,animationSpec=tween(360),label="背景延展"){index->
                        Image(art[index],null,Modifier.fillMaxSize().scale(1.22f).blur(34.dp).alpha(.62f+side*.08f),contentScale=ContentScale.Crop)
                    }
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(.26f),.44f to base.copy(.29f),.68f to Color.Black.copy(.24f),1f to base.copy(.54f))))
                }
                HorizontalPager(state=pages,modifier=Modifier.fillMaxSize(),userScrollEnabled=fraction==1f){mode->
                when(mode){
                0->Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())){
                    Spacer(Modifier.statusBarsPadding().height(48.dp))
                    Column(Modifier.padding(24.dp)){
                        Text(titles[song],fontSize=26.sp,fontWeight=FontWeight.Bold)
                        Text(singers[song],Modifier.padding(vertical=12.dp))
                        Image(art[song],null,Modifier.fillMaxWidth(.72f).aspectRatio(1f).clip(RoundedCornerShape(16.dp)))
                        Heading("歌曲资料")
                        Text("歌手　"+singers[song])
                        Text("时长　04:00",Modifier.padding(vertical=10.dp))
                        Text("音质　"+quality)
                        Spacer(Modifier.height(22.dp))
                        Text("你可能还喜欢",fontSize=19.sp,fontWeight=FontWeight.Bold)
                        listOf(1,3,5).forEach{offset->
                            val i=(song+offset)%titles.size
                            Row(Modifier.fillMaxWidth().clickable{start(i)}.padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically){
                                Image(art[i],null,Modifier.size(46.dp).clip(RoundedCornerShape(6.dp)))
                                Text(titles[i],Modifier.padding(start=12.dp))
                            }
                        }
                    }
                }
                1->BoxWithConstraints(Modifier.fillMaxSize()){
                    val extraSpace=(maxHeight-maxWidth-390.dp).coerceIn(0.dp,84.dp)
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding()){
                    Box(Modifier.fillMaxWidth().aspectRatio(1f).then(if(feed)feedSwipe else expand).clickable{jobs.launch{pages.animateScrollToPage(2)}}){
                        Box(Modifier.fillMaxSize().graphicsLayer {
                            alpha=(1f-side)*(1f-side)
                            translationY=coverOffset*.30f
                            clip=true
                            compositingStrategy=CompositingStrategy.Offscreen
                        }.drawWithContent{
                            drawContent()
                            drawRect(Brush.verticalGradient(0f to Color.Black.copy(.42f),.25f to Color.Transparent,.58f to Color.Transparent,1f to Color.Black.copy(.18f)))
                            drawRect(Brush.verticalGradient(.58f to Color.Black,.79f to Color.Black.copy(.74f),1f to Color.Transparent),blendMode=BlendMode.DstIn)
                            if(side>0f){
                                val edge=(side*.85f).coerceAtMost(.48f)
                                drawRect(Brush.horizontalGradient(0f to Color.Transparent,edge to Color.Black,1f-edge to Color.Black,1f to Color.Transparent),blendMode=BlendMode.DstIn)
                            }
                        }){
                        AnimatedContent(song,transitionSpec={
                            if(feed) slideInVertically(tween(270)){direction*it}+fadeIn(tween(150)) togetherWith
                                slideOutVertically(tween(270)){-direction*it}+fadeOut(tween(240))
                            else fadeIn(tween(220)) togetherWith fadeOut(tween(220))
                        },label="封面"){Image(art[it],null,Modifier.fillMaxSize())}
                        }

                        if(feed)Text("刷歌",Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top=38.dp),fontSize=12.sp,color=Color.White.copy(.9f))

                    }
                    Spacer(Modifier.height(extraSpace*.62f+4.dp))
                    Column(Modifier.padding(horizontal=28.dp).graphicsLayer{
                        alpha=details
                        translationY=(1-details)*12.dp.toPx()
                    }){
                        Row(verticalAlignment=Alignment.CenterVertically){
                            Text(titles[song],Modifier.weight(1f).basicMarquee(),maxLines=1,fontSize=23.sp,fontWeight=FontWeight.Medium)
                            Heart(song)
                        }
                        Text(singers[song],Modifier.padding(top=6.dp),fontSize=15.sp,color=Color.White.copy(.85f))
                        Spacer(Modifier.height(12.dp))
                        AnimatedContent(line,Modifier.clickable{jobs.launch{pages.animateScrollToPage(2)}},transitionSpec={slideInVertically{it/2}+fadeIn() togetherWith slideOutVertically{-it/2}+fadeOut()},label="歌词滚动"){index->
                            Column{
                                if(karaoke && line==index) Karaoke(lines[index],wordProgress,accent,size=17) else Text(lines[index],fontSize=17.sp)
                                Text(lines[(index+1)%lines.size],Modifier.padding(top=8.dp),color=Color.White.copy(.72f))
                            }
                        }
                        Column(Modifier.graphicsLayer{
                            alpha=controls
                            translationY=(1-controls)*10.dp.toPx()
                        }){
                        Spacer(Modifier.height(24.dp+extraSpace*.28f))
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
                            CompositionLocalProvider(LocalContentColor provides Color.White.copy(.82f)){
                                Media(R.drawable.thin_list,"添加到歌单",24){addToPlaylist(song)}
                                IconButton({sheet="音效"}){
                                    Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
                                        Icon(painterResource(R.drawable.thin_wave),"音效，当前$effect",Modifier.size(25.dp))
                                        Text(if(effect=="关闭")"Off" else "On",
                                            Modifier.align(Alignment.TopEnd).padding(top=5.dp).background(base,RoundedCornerShape(4.dp)).padding(horizontal=2.dp),
                                            fontSize=9.sp,lineHeight=11.sp,color=Color.White)
                                    }
                                }
                                val downloaded=isDownloaded(song)
                                IconButton({
                                    when{
                                        downloaded->notice="已在离线下载中"
                                        offline->notice="请联网后下载"
                                        else->saved=saved or (1 shl song)
                                    }
                                }){
                                    Box(Modifier.size(30.dp),contentAlignment=Alignment.Center){
                                        Icon(painterResource(R.drawable.thin_download),if(downloaded)"已下载" else "下载歌曲",Modifier.size(25.dp))
                                        if(downloaded)Icon(Icons.Default.CheckCircle,null,Modifier.align(Alignment.BottomEnd).size(13.dp).background(base,RoundedCornerShape(50)))
                                    }
                                }

                                Media(R.drawable.thin_more,"更多操作",24){sheet="更多"}
                            }
                        }
                        Slider(pos,{pos=it},modifier=Modifier.height(48.dp),valueRange=0f..240f,
                            thumb={Spacer(Modifier.size(1.dp))},
                            track={state->
                                Canvas(Modifier.fillMaxWidth().height(8.dp)){
                                    val y=size.height/2
                                    val x=size.width*state.value/240f
                                    drawLine(Color.White.copy(.36f),androidx.compose.ui.geometry.Offset(0f,y),androidx.compose.ui.geometry.Offset(size.width,y),1.3.dp.toPx())
                                    drawLine(Color.White,androidx.compose.ui.geometry.Offset(0f,y),androidx.compose.ui.geometry.Offset(x,y),1.3.dp.toPx())
                                }
                            })
                        Row(Modifier.fillMaxWidth().offset(y=(-8).dp),horizontalArrangement=Arrangement.SpaceBetween){
                            Text("%02d:%02d".format(pos.toInt()/60,pos.toInt()%60),fontSize=12.sp);Text("04:00",fontSize=12.sp)
                        }
                        Row(Modifier.fillMaxWidth().padding(top=0.dp,bottom=6.dp),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
                            IconButton({repeatOne=!repeatOne}){
                                Icon(painterResource(R.drawable.repeat_light),if(repeatOne)"单曲循环" else "顺序播放",tint=Color.White.copy(.8f))
                                if(repeatOne)Text("1",fontSize=10.sp)
                            }
                            Media(R.drawable.fast_rewind_round,"上一首",44){start(adjacent(-1))}
                            Play(62)
                            Media(R.drawable.fast_forward_round,"下一首",44){start(adjacent(1))}
                            Media(R.drawable.playlist_play_round,"播放队列",34){queue=true}
                        }
                        }
                    }
                }
                }
                else->{
            val state=rememberLazyListState(line)

            var following by remember { mutableStateOf(true) }
            LaunchedEffect(line,following){if(following) state.animateScrollToItem(line)}
            Box(Modifier.fillMaxSize().background(when(lyricStyle){
                "深色轻盈"->Color(0xff16191d)
                "浅色轻盈"->Color(0xfff4f5f6)
                else->Color.Transparent
            })){
                Column(Modifier.fillMaxSize().navigationBarsPadding()){
                    Spacer(Modifier.statusBarsPadding().height(48.dp))
                    Column(Modifier.fillMaxSize().padding(horizontal=16.dp)){
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Column(Modifier.weight(1f).padding(start=8.dp)){
                            Text(titles[song],fontSize=23.sp,color=lyricInk,fontWeight=FontWeight.SemiBold,maxLines=2)
                            Text(singers[song],color=lyricInk.copy(.68f),fontSize=15.sp)
                        }
                        CompositionLocalProvider(LocalContentColor provides lyricInk){Heart(song)}
                    }
                    val dragged by state.interactionSource.collectIsDraggedAsState()
                    LaunchedEffect(dragged){
                        if(dragged)following=false
                        else if(!following){delay(3200);following=true}
                    }
                    LazyColumn(Modifier.weight(1f).fillMaxWidth().graphicsLayer{
                        compositingStrategy=CompositingStrategy.Offscreen
                    }.drawWithContent{
                        drawContent()
                        drawRect(Brush.verticalGradient(0f to Color.Transparent,.11f to Color.Black,.84f to Color.Black,1f to Color.Transparent),blendMode=BlendMode.DstIn)
                    },state=state,contentPadding=PaddingValues(top=116.dp,bottom=420.dp)){
                        items(lines.size){i->
                            val current=i==line
                            val ink=if(current) lyricInk else lyricInk.copy(.64f)
                            val emphasis by animateFloatAsState(if(current)1.22f else 1f,tween(220),label="逐行强调")
                            Column(Modifier.fillMaxWidth().clickable{pos=(i*6f-offsets[song]/10f).coerceIn(0f,239.99f);following=true}.padding(horizontal=8.dp,vertical=11.dp),
                                horizontalAlignment=if(centered)Alignment.CenterHorizontally else Alignment.Start){
                                val style=Modifier.fillMaxWidth(.81f).graphicsLayer{
                                    transformOrigin=TransformOrigin(if(centered).5f else 0f,.5f);scaleX=emphasis;scaleY=emphasis
                                }
                                if(current && karaoke) Karaoke(lines[i],wordProgress,if(lightLyrics)Color(0xff0059ac) else accent,style,size=fontSize,normal=lyricInk,centered=centered)
                                else Text(lines[i],style,fontSize=fontSize.sp,lineHeight=(fontSize+8).sp,color=ink,fontWeight=if(current)FontWeight.Bold else FontWeight.Medium,textAlign=if(centered)androidx.compose.ui.text.style.TextAlign.Center else androidx.compose.ui.text.style.TextAlign.Start)
                                if(bilingual)Text(translation(song,i),Modifier.padding(top=6.dp),fontSize=(fontSize-3).sp,color=ink.copy(.72f))
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(vertical=12.dp),verticalAlignment=Alignment.CenterVertically){
                        CompositionLocalProvider(LocalContentColor provides lyricInk){
                            IconButton({sheet="歌词工具"}){
                                Box(Modifier.size(23.dp).border(1.3.dp,lyricInk.copy(.85f),RoundedCornerShape(6.dp)).semantics{contentDescription="歌词工具"},contentAlignment=Alignment.Center){
                                    Text("词",fontSize=12.sp,lineHeight=16.sp,color=lyricInk)
                                }
                            }
                            Media(R.drawable.lyric_style,"歌词样式",26){sheet="歌词样式"}
                        }
                        Spacer(Modifier.weight(1f))
                        Surface(color=lyricInk,contentColor=if(lightLyrics)Color.White else Color.Black,shape=RoundedCornerShape(50)){Play(38)}
                    }
                }
            }
        }
                }
                }
                }
            }
        }
        if(feedback!="") Surface(Modifier.align(if(full)Alignment.TopCenter else Alignment.BottomCenter).padding(top=if(full)132.dp else 0.dp,bottom=if(full)0.dp else 155.dp).zIndex(3f),shape=RoundedCornerShape(24.dp),color=scheme.inverseSurface,contentColor=scheme.inverseOnSurface){
            Text(feedback,Modifier.padding(horizontal=18.dp,vertical=11.dp),fontSize=14.sp)
        }
        Scaffold(bottomBar={
            Box(Modifier.background(scheme.surface,RoundedCornerShape(topStart=16.dp,topEnd=16.dp))){
                Column(Modifier.navigationBarsPadding()){
                    Row(Modifier.fillMaxWidth().height(54.dp).background(scheme.onSurface.copy(.035f),RoundedCornerShape(topStart=16.dp,topEnd=16.dp)).then(expand).then(switchTrack)
                        .clickable{full=true}.padding(start=16.dp,end=4.dp),verticalAlignment=Alignment.CenterVertically){
                        Box(Modifier.size(coverSide).offset(y=(-10).dp)){
                            if(fraction<1f){
                                Crossfade(song,animationSpec=tween(200),label="小封面"){Image(art[it],null,Modifier.fillMaxSize().clip(RoundedCornerShape(6.dp)))}
                                Canvas(Modifier.fillMaxSize()){
                                    val w=2.dp.toPx()
                                    val p=Path().apply{addRoundRect(androidx.compose.ui.geometry.RoundRect(w,w,size.width-w,size.height-w,androidx.compose.ui.geometry.CornerRadius(5.dp.toPx())))}
                                    val measure=PathMeasure().apply{setPath(p,true)}
                                    val part=Path()
                                    measure.getSegment(0f,measure.length*pos/240f,part,true)
                                    drawPath(part,Color(0xff00c878),style=androidx.compose.ui.graphics.drawscope.Stroke(w))
                                }
                            }
                        }
                        val caption=if(playing && pos.toInt()%16>=8) lines[line] else titles[song]+"  ·  "+singers[song]
                        AnimatedContent(caption,Modifier.weight(1f).padding(start=12.dp),
                            transitionSpec={slideInVertically{it}+fadeIn() togetherWith slideOutVertically{-it}+fadeOut()},label="播放条"){
                            Text(androidx.compose.ui.text.buildAnnotatedString{
                                append(it)
                                val split=it.indexOf("  ·  ")
                                if(split>0)addStyle(androidx.compose.ui.text.SpanStyle(color=muted,fontSize=13.sp),split,it.length)
                            },Modifier.basicMarquee(iterations=Int.MAX_VALUE,initialDelayMillis=850,velocity=36.dp),fontWeight=FontWeight.Medium,fontSize=15.sp,maxLines=1)
                        }
                        Heart(song);Play(34);Media(R.drawable.thin_queue,"播放队列",26){queue=true}
                    }
                    Row(Modifier.fillMaxWidth().heightIn(min=58.dp)){
                        tabs.forEachIndexed{i,name->
                            val selected=tab==i
                            val press=remember{MutableInteractionSource()}
                            val down by press.collectIsPressedAsState()
                            val scale by animateFloatAsState(if(down).87f else 1f,spring(.55f,700f),label="按压")
                            val pulse=remember{Animatable(0f)}
                            LaunchedEffect(selected){
                                if(selected){
                                    pulse.snapTo(1f)
                                    pulse.animateTo(0f,spring(.44f,460f))
                                }else pulse.snapTo(0f)
                            }
                            val ink by animateColorAsState(if(selected)scheme.onBackground else muted,tween(145),label="导航文字")
                            Column(Modifier.weight(1f).selectable(selected,interactionSource=press,indication=null,role=Role.Tab,onClick={
                                if(i==1){
                                    if(available(song)){feedDrag=0f;feed=true;playing=true;full=true;if(!hintSeen){feedback="刷歌 · 在封面上下滑动切歌";hintSeen=true}}
                                    else notice="请先选择离线可播放的歌曲"
                                }else{tab=i;page="";query=""}
                            }).padding(vertical=6.dp),horizontalAlignment=Alignment.CenterHorizontally){
                                Crossfade(selected,Modifier.size(29.dp).graphicsLayer{
                                    val k=pulse.value
                                    scaleX=scale*(1f-.21f*k)
                                    scaleY=scale*(1f-.24f*k)
                                    rotationZ=when(i){1->-32f*k;2->45f*k;else->0f}
                                    translationY=if(i==0||i==3)3.dp.toPx()*k else 0f
                                },animationSpec=tween(145),label="图标填充"){active->
                                    Icon(painterResource(if(active)solid[i] else normal[i]),null,Modifier.fillMaxSize(),tint=ink)
                                }
                                Text(name,fontSize=11.sp,lineHeight=17.sp,color=ink,fontWeight=if(selected)FontWeight.SemiBold else FontWeight.Normal)
                            }
                        }
                    }
                }
            }
        }){padding->
            key(tab,page){
                val enter=remember{Animatable(0f)}
                LaunchedEffect(Unit){enter.animateTo(1f,tween(185))}
                Column(Modifier.padding(padding).fillMaxSize().graphicsLayer{
                    alpha=enter.value
                    translationX=if(page!="") (1-enter.value)*24.dp.toPx() else 0f
                }.verticalScroll(if(page!="")rememberScrollState() else when(tab){0->homeScroll;2->libraryScroll;else->profileScroll}).padding(horizontal=16.dp,vertical=12.dp)){
                    if(page!=""){
                        Row(verticalAlignment=Alignment.CenterVertically){Action(Icons.Default.ArrowBack,"返回"){back()};Heading(page)}
                    }else Row(verticalAlignment=Alignment.CenterVertically){
                        if(tab==0||tab==2) Row(Modifier.weight(1f).height(48.dp).clip(RoundedCornerShape(24.dp)).background(scheme.onBackground.copy(.05f)).clickable{page="搜索"}.padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically){
                            Icon(Icons.Default.Search,null);Text("  搜索歌曲、歌手",color=muted)
                        } else {Text(tabs[tab],fontSize=22.sp,fontWeight=FontWeight.SemiBold);Spacer(Modifier.weight(1f))}
                        if(offline) Text("离线",Modifier.padding(start=12.dp),color=muted,fontSize=13.sp)
                        if(tab==0||tab==2) Media(R.drawable.download,"离线下载",25){page="离线下载"}
                    }
                    when(page){
                        in playlists->{
                            val mask=masks[playlists.indexOf(page)]
                            if(mask==0){
                                Text("歌单还是空的，可在歌曲旁点 ＋ 添加",color=muted)
                                TextButton({tab=2;mode=0;page=""}){Text("去曲库添加歌曲")}
                            }
                            titles.indices.filter{mask and (1 shl it)!=0}.forEach{Track(it)}
                        }
                        "搜索"->{
                            val focus=remember{FocusRequester()}
                            LaunchedEffect(Unit){focus.requestFocus()}
                            OutlinedTextField(query,{query=it},Modifier.fillMaxWidth().focusRequester(focus),singleLine=true,label={Text("歌曲、歌手")})
                            val found=titles.indices.filter{(titles[it]+singers[it]).contains(query)}
                            found.forEach{Track(it)}
                            if(found.isEmpty()){Text("没有找到歌曲");TextButton({query=""}){Text("清空搜索")}}
                        }
                        "我的收藏","离线下载"->{
                            val mask=if(page=="我的收藏")likes else saved
                            titles.indices.filter{mask and (1 shl it)!=0}.forEach{Track(it)}
                            if(mask==0){Text("还没有收藏");Button({tab=2;page=""}){Text("去曲库看看")}}
                        }
                        else->when(tab){
                            0->{
                                val offset by animateDpAsState((channel*74).dp,tween(210),label="频道滑块")
                                Box(Modifier.horizontalScroll(rememberScrollState()).padding(vertical=8.dp)){
                                    Box(Modifier.align(Alignment.CenterStart).offset(x=offset).size(68.dp,36.dp).background(if(dark) Color(0xff383b3e) else Color(0xffe2e6e9),RoundedCornerShape(50)))
                                    Row{
                                        listOf("推荐","新歌","歌单","电台").forEachIndexed{i,name->
                                            val ink by animateColorAsState(if(channel==i)scheme.onBackground else muted,tween(175),label="频道颜色")
                                            Box(Modifier.size(74.dp,48.dp).selectable(i==channel,remember{MutableInteractionSource()},null,role=Role.Tab){channel=i;rotate=0},contentAlignment=Alignment.Center){
                                                Text(name,fontSize=16.sp,color=ink,fontWeight=if(channel==i)FontWeight.Bold else FontWeight.Normal)
                                            }
                                        }
                                    }
                                }
                                val order=remember{
                                    val catalog=listOf(4,6,5,7,8,9,11,1,2,10,12,3,0).filter{it!=song}
                                    val favorites=titles.indices.filter{likes and (1 shl it)!=0}
                                    // 样板按收藏曲目的风格和场景标签推荐，固定本次浏览顺序。
                                    val genres=listOf("流行","独立","流行","电子","独立","器乐","流行","电子","流行","爵士","电子","独立","器乐")
                                    val moods=listOf("傍晚","夜晚","清晨","夜晚","傍晚","清晨","清晨","夜晚","清晨","夜晚","傍晚","傍晚","清晨")
                                    catalog.sortedByDescending{i->
                                        if(i in favorites) -1 else favorites.map{j->
                                            (if(genres[i]==genres[j]) 2 else 0)+(if(moods[i]==moods[j]) 1 else 0)
                                        }.sum()
                                    }
                                }
                                AnimatedContent(channel,transitionSpec={
                                    val dir=if(targetState>initialState)1 else -1
                                    slideInHorizontally(tween(200)){dir*it/6}+fadeIn(tween(175)) togetherWith slideOutHorizontally(tween(180)){-dir*it/6}+fadeOut(tween(120))
                                },label="频道内容"){section->
                                Column{
                                val curated=remember(section,order){when(section){
                                    1->titles.indices.reversed().filter{it!=song}
                                    2->listOf(11,1,3,9,10,7,0,4,12,2,6,8,5).filter{it!=song}
                                    3->listOf(2,7,11,1,6,9,4,8,10,12,3,0,5).filter{it!=song}
                                    else->order
                                }}
                                fun pick(index:Int)=curated[index%curated.size]
                                val features=listOf(listOf("为你推荐","每日精选","随心听"),listOf("新鲜上架","独立新声","本周新曲"),listOf("出发之前","晚风来信","午后唱片"),listOf("随心听","夜航电台","公路电台"))[section]
                                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(12.dp)){
                                    features.forEachIndexed{k,name->
                                        val i=pick(k)
                                        Box(Modifier.width(158.dp).height(202.dp).clip(RoundedCornerShape(13.dp)).clickable{start(i)}){
                                            Image(art[i],null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
                                            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(.68f),.43f to Color.Transparent,1f to Color.Black.copy(.7f))))
                                            Text(name,Modifier.padding(12.dp),fontSize=20.sp,fontWeight=FontWeight.Bold,color=Color.White)
                                            Row(Modifier.align(Alignment.BottomStart).padding(start=12.dp,bottom=6.dp),verticalAlignment=Alignment.CenterVertically){
                                                Text(if(available(i))singers[i] else "未下载",Modifier.weight(1f),color=Color.White,fontSize=13.sp,maxLines=1)
                                                Box(Modifier.size(44.dp),contentAlignment=Alignment.Center){
                                                    if(!available(i))Text("不可播",color=Color.White,fontSize=11.sp) else Icon(painterResource(R.drawable.play_arrow_round),"播放",Modifier.size(30.dp).background(Color.White,RoundedCornerShape(50)),tint=Color.Black)
                                                }
                                            }
                                        }
                                    }
                                }
                                Spacer(Modifier.height(14.dp))
                                Row(verticalAlignment=Alignment.CenterVertically){
                                    Text(listOf("今天听点不一样的","新歌速听","歌单里的宝藏","随机遇见")[section],Modifier.weight(1f),fontSize=18.sp,fontWeight=FontWeight.SemiBold)
                                    Action(Icons.Default.Refresh,"换一组"){rotate=(rotate+1)%3}
                                }
                                repeat(3){Track(pick(3+(it+rotate*3)%9))}
                                Heading(listOf("换个地方听音乐","更多新面孔","收藏灵感","电台精选")[section])
                                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(12.dp)){
                                    repeat(3){k->
                                        val i=pick(3+(3+k+rotate*3)%9)
                                        Column(Modifier.width(122.dp).clickable{start(i)}){
                                            Image(art[i],null,Modifier.size(122.dp).clip(RoundedCornerShape(10.dp)).alpha(if(available(i))1f else .45f))
                                            if(!available(i))Text("离线不可播",fontSize=12.sp,color=muted)
                                            Text(titles[i],Modifier.padding(vertical=6.dp),maxLines=1,overflow=TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                                Heading("继续探索")
                                run{
                                    Row(Modifier.padding(bottom=14.dp),horizontalArrangement=Arrangement.spacedBy(12.dp)){
                                        repeat(2){col->
                                            val i=pick(3+(6+col+rotate*3)%9)
                                            Column(Modifier.weight(1f).clickable{start(i)}){
                                                Image(art[i],null,Modifier.fillMaxWidth().aspectRatio(1.28f).clip(RoundedCornerShape(12.dp)),contentScale=ContentScale.Crop)
                                                Text(titles[i],Modifier.padding(top=6.dp),maxLines=1,overflow=TextOverflow.Ellipsis)
                                                Text(if(available(i))singers[i] else "离线不可播",fontSize=13.sp,color=muted)
                                            }
                                        }
                                    }
                                }
                            }
                                }
                                }
                            2->{
                                Row(horizontalArrangement=Arrangement.spacedBy(12.dp)){
                                    listOf("歌曲","歌手","已下载").forEachIndexed{i,s->Text(s,Modifier.clip(RoundedCornerShape(24.dp)).clickable{mode=i}.background(if(mode==i) scheme.onSurface.copy(.09f) else Color.Transparent).padding(horizontal=15.dp,vertical=12.dp),color=if(mode==i)scheme.onSurface else muted,fontWeight=if(mode==i)FontWeight.Bold else FontWeight.Normal)}
                                }
                                titles.indices.forEach{i->if(mode!=2||isDownloaded(i)){
                                    if(mode==1)Heading(singers[i]);Track(i)
                                }}
                            }
                            else->{
                                AccountCard(member,server,art[2]){logout=true}
                                Row(Modifier.fillMaxWidth().padding(vertical=12.dp)){
                                listOf("我的收藏","离线下载","播放队列").forEachIndexed{index,s->
                                    Column(Modifier.weight(1f).clickable{if(s=="播放队列")queue=true else page=s},horizontalAlignment=Alignment.CenterHorizontally){
                                        when(index){
                                            1->Icon(painterResource(R.drawable.download),null)
                                            2->Icon(painterResource(R.drawable.playlist_play_round),null)
                                            else->Icon(Icons.Default.Favorite,null)
                                        }
                                        Text(s,Modifier.padding(top=8.dp),fontSize=13.sp)
                                    }
                                }
                                }
                                Heading("我的歌单")
                                playlists.forEachIndexed{i,name->
                                    ListItem(leadingContent={
                                        val first=titles.indices.firstOrNull{masks[i] and (1 shl it)!=0}
                                        Box(Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)).background(scheme.surfaceVariant),contentAlignment=Alignment.Center){
                                            if(first==null)Icon(painterResource(R.drawable.playlist_play_round),null,tint=muted) else Image(art[first],null,Modifier.fillMaxSize())
                                        }
                                    },headlineContent={Text(name)},trailingContent={Text("${masks[i].countOneBits()} 首   ›",color=muted)},modifier=Modifier.clickable{page=name})
                                }
                                Heading("最近播放")
                                Row(horizontalArrangement=Arrangement.spacedBy(12.dp)){
                                    listOf(song,(song+1)%titles.size,(song+2)%titles.size).forEach{i->
                                        Column(Modifier.weight(1f).clickable{start(i)}){
                                            Image(art[i],null,Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(12.dp)))
                                            Text(titles[i],Modifier.padding(top=8.dp),fontSize=14.sp)
                                        }
                                    }
                                }
                                Heading("样板设置")
                                ListItem(headlineContent={Text("深色模式")},trailingContent={Switch(dark,{dark=it})})
                                ListItem(headlineContent={Text("模拟断网")},trailingContent={Switch(offline,{offline=it;if(!available(song))playing=false})})
                            }
                        }
                    }
                }
            }
        }
        }
        val lyricPanel=sheet in listOf("歌词样式","调整快慢","字体字号")
        if(sheet!="") MaterialTheme(colorScheme=if(lyricPanel)darkColorScheme(primary=Color(0xff38d78d),surface=Color(0xff1a1b1e)) else scheme){
        ModalBottomSheet(onDismissRequest={sheet=""},containerColor=MaterialTheme.colorScheme.surface){
            Column(Modifier.padding(horizontal=24.dp).navigationBarsPadding().verticalScroll(rememberScrollState())){
                Heading(if(sheet=="更多")titles[song] else sheet)
                when(sheet){
                    "添加到歌单"->{
                        Text(titles[target],color=muted)
                        playlists.forEachIndexed{i,name->
                            val bit=1 shl target
                            val added=masks[i] and bit!=0
                            ListItem(headlineContent={Text(name)},trailingContent={Text(if(added)"已添加" else "${masks[i].countOneBits()} 首")},
                                modifier=Modifier.clickable(enabled=!added){
                                    masks=masks.copyOf().also{it[i]=it[i] or bit}
                                    sheet=""
                                    feedback="已添加到「$name」"
                                })
                        }
                    }
                    "更多"->{
                        ListItem(headlineContent={Text("添加到歌单")},modifier=Modifier.clickable{addToPlaylist(song)})
                        ListItem(headlineContent={Text("播放模式")},trailingContent={Text(if(repeatOne)"单曲循环" else "顺序播放")},modifier=Modifier.clickable{repeatOne=!repeatOne})
                        ListItem(headlineContent={Text("播放列表")},modifier=Modifier.clickable{sheet="";queue=true})
                        ListItem(headlineContent={Text("歌手　"+singers[song])},modifier=Modifier.clickable{sheet="";jobs.launch{pages.animateScrollToPage(0)}})
                        ListItem(headlineContent={Text("音质　"+quality)},modifier=Modifier.clickable{sheet="音质选择"})
                    }
                    "歌词工具"->{
                        ListItem(headlineContent={Text("字体字号")},trailingContent={Text("›")},modifier=Modifier.clickable{sheet="字体字号"})
                        ListItem(headlineContent={Text("逐字高亮")},trailingContent={Switch(karaoke,{karaoke=it})})
                        ListItem(headlineContent={Text("双语歌词")},trailingContent={Switch(bilingual,{bilingual=it})})
                        ListItem(headlineContent={Text("调整快慢")},trailingContent={Text("›")},modifier=Modifier.clickable{sheet="调整快慢"})
                    }
                    "字体字号"->{
                        ChoiceRow(listOf("小","标准","大","超大"),fontStep){fontStep=it}
                        Heading("歌词版式")
                        ChoiceRow(listOf("歌词居左","歌词居中"),if(centered)1 else 0){centered=it==1}
                    }
                    "调整快慢"->{
                        val value=offsets[song]
                        Text("歌词进度  "+when{value==0->"正常";value>0->"提前 ${value/10f} 秒";else->"延后 ${-value/10f} 秒"})
                        ChoiceRow(listOf("延后 0.1 秒","重置","提前 0.1 秒"),-1){index->
                            offsets=offsets.copyOf().also{it[song]=when(index){0->value-1;1->0;else->value+1}.coerceIn(-300,300)}
                        }
                        TextButton({sheet=""},Modifier.fillMaxWidth()){Text("完成")}
                    }
                    "歌词样式"->StyleCards(art[song],titles[song],lyricStyle){lyricStyle=it;sheet=""}
                    else->{
                        val options=when(sheet){
                            "音质选择"->listOf("无损","高品质","标准")
                            "音效"->listOf("关闭","环绕","人声增强")
                            else->listOf("探索模式","默认模式","熟悉模式")
                        }
                        val chosen=when(sheet){
                            "音质选择"->quality
                            "音效"->effect
                            else->listening
                        }
                        options.forEach{option->
                            Row(Modifier.fillMaxWidth().height(58.dp).clickable{
                                when(sheet){
                                    "音质选择"->quality=option
                                            "音效"->effect=option
                                    else->{listening=option;feed=true}
                                }
                                sheet=""
                            },verticalAlignment=Alignment.CenterVertically){
                                Text(option,Modifier.weight(1f))
                                RadioButton(option==chosen,onClick=null)
                            }
                        }
                    }
                }
            }
        }
        }
        if(queue) ModalBottomSheet(containerColor=scheme.surface,onDismissRequest={queue=false}){
            Column(Modifier.padding(horizontal=16.dp).verticalScroll(rememberScrollState())){
                Heading("播放队列 · ${orderIds.size} 首")
                val at=orderIds.indexOf(song)
                Text("当前 · ${titles[song]}  %02d:%02d".format(pos.toInt()/60,pos.toInt()%60),color=muted)
                (orderIds.drop(at)+orderIds.take(at)).forEach { id ->
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Box(Modifier.weight(1f)){Track(id)}
                        if(id!=song)Action(Icons.Default.Close,"移出队列"){
                            orderIds=orderIds.filterNot{it==id}.toIntArray()
                        }
                    }
                }
            }
        }
        if(logout)AlertDialog(onDismissRequest={logout=false},title={Text("退出登录？")},
            text={Text("退出后可重新选择服务器。本次演示的歌单和下载状态会清空。")},
            confirmButton={TextButton({signOut()}){Text("退出登录")}},
            dismissButton={TextButton({logout=false}){Text("取消")}})
        if(notice!="") AlertDialog(onDismissRequest={notice=""},text={Text(notice)},confirmButton={TextButton({notice=""}){Text("知道了")}},dismissButton={
            if(offline)TextButton({notice="";closePlayer();queue=false;page="离线下载"}){Text("查看离线下载")}
        })
    }
}

@Composable fun AccountCard(account:String,host:String,portrait:ImageBitmap,onAction:()->Unit){
    val colors=MaterialTheme.colorScheme
    val signedIn=account.isNotEmpty()
    Surface(Modifier.fillMaxWidth().padding(top=14.dp,bottom=6.dp),shape=RoundedCornerShape(20.dp),color=colors.surface){
        Row(Modifier.padding(horizontal=14.dp,vertical=18.dp),verticalAlignment=Alignment.CenterVertically){
            val avatar=Modifier.size(54.dp).clip(RoundedCornerShape(50))
            if(signedIn) Image(portrait,null,avatar)
            else Icon(painterResource(R.drawable.person_light),null,avatar.background(colors.surfaceVariant).padding(12.dp))
            Column(Modifier.weight(1f).padding(horizontal=12.dp)){
                Text(account.ifEmpty{"未登录"},fontSize=20.sp,fontWeight=FontWeight.SemiBold,maxLines=1,overflow=TextOverflow.Ellipsis)
                Text(host.ifEmpty{"连接音乐服务器"},Modifier.padding(top=4.dp),fontSize=13.sp,color=colors.onSurfaceVariant,maxLines=2,overflow=TextOverflow.Ellipsis)
            }
            if(signedIn) OutlinedButton(onAction,contentPadding=PaddingValues(horizontal=14.dp),border=BorderStroke(1.dp,colors.outline.copy(.42f))){
                Text("退出登录",color=colors.onSurface,fontSize=13.sp)
            }else Button(onAction,contentPadding=PaddingValues(horizontal=14.dp)){Text("登录服务器",fontSize=13.sp)}
        }
    }
}
