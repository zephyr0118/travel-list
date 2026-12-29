package com.example.tripexecutor.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.sp

/** Use the full line for time, ticket and billing details at larger text sizes.
 * Scope this to the offline summary and album status. */
@Composable internal fun StatusCaption(text:String,color:Color=Sub){
    if(LocalDensity.current.fontScale<=1.2f)Caption(text,color)
    else Text(text,Modifier.fillMaxWidth(),style=LocalTextStyle.current.copy(lineBreak=LineBreak.Heading),
        fontSize=13.sp,lineHeight=19.sp,letterSpacing=0.sp,color=color)
}

@Composable internal fun StatusActions(actions:@Composable ()->Unit){
    if(LocalDensity.current.fontScale>1.2f)Column(Modifier.fillMaxWidth()){actions()}
    else Strip{actions()}
}
