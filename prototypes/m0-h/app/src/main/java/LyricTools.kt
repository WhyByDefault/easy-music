package app.easymusic.android

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.*

private val opening = listOf("Sunset rests on my shoulder","Moonlight rocks the sail","A letter from the hills","Let the needle linger","Sea wind through old strings","Water whispers in the woods","Sunlight in your eyes","The last train in the rain","Spring in an envelope","Brass sings into the night","Back to where we began","The highway bends ahead","A sea beyond the hills")
fun translation(song:Int,index:Int):String {
    val verse=listOf(opening[song],"Along yesterday’s road","I hear you singing softly","On every ordinary day",
        "Street lights come on one by one","Behind a passing window","Old memories grow warm","A letter still on its way",
        "When the last train pulls in","Let’s take the long way home",opening[song],"You called the distance home",
        "Let the breeze wish me goodnight","The moon climbs over the wall","That summer’s face","Still in a faded frame",
        "Half my starlight is yours","Tomorrow we’ll see the sea","The tide calls from afar","A quiet reply")
    return verse[index%verse.size]
}

@Composable fun StyleCards(art:ImageBitmap,title:String,selected:String,choose:(String)->Unit){
    Row(Modifier.padding(bottom=22.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)){
        listOf("跟随播放器","深色轻盈","浅色轻盈").forEachIndexed{i,name->
            val ink=if(i==2)Color.Black else Color.White
            Column(Modifier.weight(1f).clickable{choose(name)},horizontalAlignment=Alignment.CenterHorizontally){
                val shape=RoundedCornerShape(10.dp)
                Box(Modifier.fillMaxWidth().aspectRatio(.65f).clip(shape).background(if(i==2)Color(0xffeef5fd) else Color(0xff102333))
                    .border(2.dp,if(selected==name)Color(0xff00ce83) else Color.Transparent,shape)){
                    if(i==0)Image(art,null,Modifier.fillMaxSize().blur(18.dp).alpha(.55f),contentScale=ContentScale.Crop)
                    Column(Modifier.padding(9.dp)){
                        Text(title,maxLines=1,fontSize=12.sp,color=ink)
                        Spacer(Modifier.height(12.dp))
                        listOf("沿着昨天走过的路","我听见你轻声地唱","在每一个平凡的日子里","街角的灯一盏盏亮").forEachIndexed{j,t->
                            Text(t,fontSize=9.sp,lineHeight=21.sp,maxLines=1,color=if(j==1)Color(0xff57afff) else ink.copy(.74f))
                        }
                    }
                }
                Text(if(i==0)"跟随播放器样式" else name,Modifier.padding(top=8.dp),fontSize=12.sp)
            }
        }
    }
}

@Composable fun ChoiceRow(names:List<String>,selected:Int,choose:(Int)->Unit){
    Row(Modifier.fillMaxWidth().padding(vertical=10.dp),horizontalArrangement=Arrangement.spacedBy(6.dp)){
        names.forEachIndexed{i,name->
            Box(Modifier.weight(1f).height(48.dp).border(1.dp,if(i==selected)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(.3f),RoundedCornerShape(10.dp)).clickable{choose(i)},contentAlignment=Alignment.Center){
                Text(name,fontSize=14.sp)
            }
        }
    }
}
