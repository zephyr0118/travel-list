package com.example.tripexecutor.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*

@Composable internal fun SightHeading(label:String,modifier:Modifier=Modifier){
    Text(label,modifier.semantics{heading()},color=coal,fontSize=19.sp,lineHeight=27.sp,fontWeight=FontWeight.Medium)
}

@Composable internal fun SightPill(text:String,accent:Boolean=false) {
    val tint=if(!accent)muted else if(paper==Color.White)Color(0xffac6102) else Color(0xffffc770)
    val base=if(accent)Color(0xffffa622).copy(.13f) else chalk
    Text(text,Modifier.background(base,RoundedCornerShape(5.dp)).padding(horizontal=6.dp,vertical=2.dp),
        color=tint,fontSize=12.sp,lineHeight=16.sp,fontWeight=FontWeight.Medium)
}

@Composable internal fun SightFact(icon:ImageVector,label:String,note:String,open:(()->Unit)?=null){
    Row(Modifier.fillMaxWidth().then(if(open!=null)Modifier.clickable(role=Role.Button,onClick=open) else Modifier)
        .padding(vertical=9.dp),verticalAlignment=Alignment.Top){
        Icon(icon,null,Modifier.padding(top=2.dp).size(17.dp),tint=coal)
        Space(8)
        Column(Modifier.weight(1f)){
            Text(label,color=coal,fontSize=15.sp,lineHeight=21.sp,fontWeight=FontWeight.Medium)
            Gap(4)
            Text(note,color=muted,fontSize=14.sp,lineHeight=21.sp)
        }
        if(open!=null) Icon(Icons.Outlined.ChevronRight,null,Modifier.size(18.dp),tint=quiet)
    }
}

// Decorative category marks. No photograph, inferred position or access
// information is associated with them. The descriptive text is the label.
private enum class Mark(val words:String) {
    ARCH("坊阙"), GATE("门关扉"), HALL("殿宫堂祠"), PAVILION("亭榭"), PAGODA("塔阁寺庙楼院"), BRIDGE("桥堤"),
    WATER("海滩溪湖泉河池湾岸岛水江港滨潭"), TREE("园花林树竹苑梅松樱草"),
    MUSEUM("馆展厅舍址祭陵碑史博宅"), VIEW("峰山岭崖岩台坡顶洞谷石"), WALK("")
}

@Composable internal fun SightMark(name:String) {
    val type=remember(name){
        val label=name.substringAfterLast(" · ")
        label.lastOrNull()?.let{last->Mark.entries.firstOrNull{last in it.words}}
            ?: Mark.entries.firstOrNull{m->label.any{it in m.words}} ?: Mark.WALK
    }
    Canvas(Modifier.size(42.dp).padding(1.dp)) {
        scale(size.minDimension/48f,pivot=Offset.Zero) {
            val navy=Color(0xff364e64)
            val water=Color(0xff63c5ef)
            val blue=Color(0xff4b8fdc)
            val jade=Color(0xff42b79a)
            val forest=Color(0xff208574)
            val lime=Color(0xff99d46c)
            val coral=Color(0xffe3624e)
            val wine=Color(0xffac423b)
            val gold=Color(0xffffb647)
            val sand=Color(0xffffe0a6)
            val ice=Color(0xffb6d9fc)
            val white=Color.White
            fun bar(x:Int,y:Int,w:Int,h:Int,c:Color,r:Float=1f) =
                drawRoundRect(c,Offset(x.toFloat(),y.toFloat()),Size(w.toFloat(),h.toFloat()),CornerRadius(r))
            fun dot(x:Int,y:Int,r:Int,c:Color)=drawCircle(c,r.toFloat(),Offset(x.toFloat(),y.toFloat()))
            fun shape(c:Color,vararg coords:Int) {
                val p=Path()
                p.moveTo(coords[0].toFloat(),coords[1].toFloat())
                for(i in 2 until coords.size step 2)p.lineTo(coords[i].toFloat(),coords[i+1].toFloat())
                p.close()
                drawPath(p,c)
            }
            fun roof(y:Int,w:Int,c:Color){
                shape(c,24-w,y-3,27-w,y-2,20,y-8,28,y-8,21+w,y-2,24+w,y-3,21+w,y+2,27-w,y+2)
                bar(27-w,y+1,w*2-6,2,navy)
            }
            fun tree(x:Int,y:Int,tone:Color){
                bar(x-1,y,2,12,forest)
                dot(x,y-4,6,tone)
                dot(x-3,y,5,tone)
                dot(x+3,y,5,tone)
                dot(x+2,y-5,2,white.copy(.26f))
            }
            fun sun(){dot(34,12,7,gold);dot(32,10,3,sand)}
            drawOval(Color(0x18085277),Offset(5f,39f),Size(38f,5f))
            when(type){
                Mark.ARCH -> {
                    bar(6,19,36,4,coral)
                    for(x in listOf(9,17,31,39)){
                        bar(x-2,20,4,19,coral);bar(x-2,23,4,3,wine)
                        bar(x-3,37,6,4,navy)
                    }
                    bar(17,12,14,13,wine)
                    bar(19,16,10,5,gold)
                    roof(18,22,forest)
                    roof(12,14,jade)
                    bar(20,17,8,3,sand)
                }
                Mark.GATE -> {
                    bar(6,20,36,20,Color(0xffefd1a6))
                    bar(5,22,38,3,Color(0xffd99d68))
                    dot(24,32,7,navy);bar(17,32,14,8,navy)
                    for (x in listOf(9,35))bar(x,25,4,14,Color(0xffffe7c0))
                    bar(6,38,10,3,blue);bar(32,38,10,3,blue)
                    roof(18,22,blue)
                    shape(ice,9,15,20,8,28,8,39,15,27,12,21,12)
                    bar(19,17,10,4,navy);bar(21,18,6,2,sand)
                }
                Mark.PAVILION -> {
                    sun();tree(11,29,jade)
                    bar(14,21,4,17,wine);bar(32,21,4,17,wine)
                    bar(18,24,2,13,coral);bar(30,24,2,13,coral)
                    bar(13,22,24,4,coral);bar(12,37,26,3,navy)
                    bar(9,40,32,2,forest)
                    shape(forest,5,19,13,18,24,6,35,18,43,19,39,23,9,23)
                    shape(jade,14,19,24,6,28,19);dot(24,6,2,gold)
                }
                Mark.HALL -> {
                    bar(7,20,34,18,coral);bar(10,21,28,14,sand)
                    for(x in listOf(9,16,32,39))bar(x-1,20,3,18,wine)
                    bar(20,24,8,13,navy);bar(23,27,2,10,gold)
                    bar(4,37,40,3,navy);bar(15,40,18,2,blue)
                    roof(18,22,Color(0xff3285bc));roof(13,15,water)
                    bar(18,18,12,5,navy);bar(20,19,8,2,sand)
                }
                Mark.PAGODA -> {
                    bar(23,2,2,12,navy);dot(24,4,2,gold)
                    for(i in 0..2){
                        val w=7+i*2
                        bar(24-w,13+i*9,w*2,10,coral)
                        for(x in listOf(20,26))bar(x,15+i*9,2,6,sand)
                        roof(13+i*9,13+i*3,if(i==1)gold else Color(0xffef9238))
                    }
                    bar(21,34,6,7,wine);bar(10,40,28,2,navy)
                }
                Mark.MUSEUM -> {
                    bar(8,34,32,5,blue)
                    bar(5,39,38,3,navy)
                    bar(9,16,30,18,Color(0xffd1e8fb))
                    for(x in listOf(11,19,27,35)){
                        bar(x-2,16,4,18,Color(0xfffff1d4));bar(x+1,18,2,16,ice)
                        bar(x-3,32,6,3,blue);bar(x-3,16,6,3,blue)
                    }
                    shape(blue,3,16,24,4,45,16)
                    shape(ice,10,14,24,7,38,14)
                    dot(24,12,2,gold);bar(4,15,40,3,navy)
                }
                Mark.TREE -> {
                    sun();tree(12,27,lime);tree(34,28,jade)
                    bar(22,21,4,20,navy);dot(23,16,10,jade)
                    dot(17,22,8,jade);dot(30,21,9,forest);dot(20,12,4,lime)
                    bar(5,39,38,3,forest)
                }
                Mark.BRIDGE -> {
                    sun();bar(3,34,42,3,water);bar(10,39,18,2,blue);bar(31,39,8,2,water)
                    val path=Path().apply{moveTo(4f,33f);cubicTo(6f,10f,42f,10f,44f,33f)}
                    drawPath(path,coral,style=Stroke(5f,cap=StrokeCap.Round))
                    for(x in listOf(5,13,24,35,43)){
                        val y=when(x){24->8;13,35->11;else->20}
                        bar(x-1,y,2,9,wine);dot(x,y,2,gold)
                    }
                }
                Mark.WATER -> {
                    sun();shape(ice,4,31,21,6,21,31);shape(blue,22,31,22,12,36,31)
                    shape(navy,4,32,42,32,35,38,10,38);bar(3,37,41,3,water);bar(16,42,17,2,blue)
                }
                Mark.VIEW -> {
                    sun();shape(jade,2,39,21,7,40,39);shape(forest,21,7,20,39,40,39)
                    shape(ice,14,19,21,7,29,20,22,17,19,21)
                    shape(lime,24,39,35,22,47,39);bar(3,39,43,2,forest)
                }
                Mark.WALK -> {
                    bar(22,4,4,36,navy)
                    shape(water,6,9,38,9,45,14,38,19,6,19);bar(11,13,19,2,white)
                    shape(gold,3,26,10,21,40,21,40,31,10,31);bar(17,25,17,2,white)
                    bar(13,39,22,3,jade);dot(34,37,4,lime);dot(12,38,3,jade)
                }
            }
        }
    }
}
