package com.hunter.screentranslator.util

/** Locate small closed white balloons using the paper surrounding each glyph. A contour
 * belongs to the paper outside it, so adjacent balloons never share their lettering. */
internal object ComicPanel {
    data class Box(val l: Int, val t: Int, val r: Int, val b: Int) {
        val w get() = r - l
        val h get() = b - t
        fun contains(x: Int, y: Int) = x in l until r && y in t until b
    }
    data class Balloon(val paper: Box, val columns: List<Box>)
    private class Area(val bounds: Box) {
        val strokes = mutableListOf<Int>()
    }

    /** Discard only flat, non-white letterboxing. A page on its own keeps its margins. */
    fun content(w: Int, h: Int, pixels: IntArray): Box {
        fun flat(y: Int): Boolean {
            val color = pixels[y*w+w/2]
            if (color and 255 > 125) return false
            return (1..40).count { OverlayInk.distance(pixels[y*w+it*(w-1)/41],color)<12 } >= 39
        }
        val limit = h / 3
        val min = maxOf(5, h / 80)
        val bottom = (h-1 downTo h-limit).takeWhile(::flat).size
        if (bottom < min) return Box(0,0,w,h)
        var top = 0
        var run = 0
        for (y in 0 until limit) {
            if (flat(y)) { run++; if (run >= min) top = y+1 } else run = 0
            if (top > 0 && y - top > h / 16) break
        }
        return if (top >= min && h - top - bottom > w / 2) Box(0,top,w,h-bottom) else Box(0,0,w,h)
    }

    fun detect(w: Int, h: Int, pixels: IntArray, page: Box): List<Balloon> {
        val mark = IntArray(w*h)
        val queue = IntArray(w*h)
        val regions = hashMapOf<Int,Area>()
        var label = 0
        for (i in pixels.indices) {
            if (mark[i]!=0 || pixels[i] and 255 < 200) continue
            label++
            var count=1
            var head=0
            mark[i]=label
            queue[0]=i
            var l=w; var r=0; var t=h; var b=0
            while(head<count) {
                val p=queue[head++]
                val x=p%w; val y=p/w
                l=minOf(l,x); r=maxOf(r,x+1); t=minOf(t,y); b=maxOf(b,y+1)
                for(k in 0..3) {
                    val j=when(k) {
                        0 -> if (x>0) p-1 else continue
                        1 -> if (x<w-1) p+1 else continue
                        2 -> if (y>0) p-w else continue
                        else -> if(y<h-1) p+w else continue
                    }
                    if (mark[j]!=0 || pixels[j] and 255 < 200) continue
                    mark[j]=label; queue[count++]=j
                }
            }
            if (r-l in 18..w/3 && b-t in 26..page.h/2 && t>=page.t && b<=page.b &&
                count*10 >= (r-l)*(b-t)*4 && b-t >= (r-l)*.75f) {
                regions[label]=Area(Box(l,t,r,b))
            }
        }
        for (i in pixels.indices) {
            if (mark[i]!=0) continue
            val area=regions[if (i>=w) mark[i-w] else -1]
            var count=1
            var head=0
            mark[i]=-1; queue[0]=i
            var l=w; var r=0; var t=h; var b=0
            while(head<count) {
                val p=queue[head++]
                val x=p%w; val y=p/w
                l=minOf(l,x); r=maxOf(r,x+1); t=minOf(t,y); b=maxOf(b,y+1)
                for(yy in maxOf(0,y-1)..minOf(h-1,y+1)) for(xx in maxOf(0,x-1)..minOf(w-1,x+1)) {
                    val j=yy*w+xx
                    if(mark[j]==0){mark[j]=-1;queue[count++]=j}
                }
            }
            if (area==null || count<2 || r-l>w/10 || b-t>h/12) continue
            val box=area.bounds
            if(l<=box.l || r>=box.r || t<=box.t || b>=box.b) continue
            for (j in 0 until count) {
                val p=queue[j]
                if (pixels[p] and 255 < 158) area.strokes.add(p)
            }
        }
        return regions.values.mapNotNull { area ->
            val ink=area.strokes
            if (ink.size < 10) return@mapNotNull null
            val box=area.bounds
            val columns=mutableListOf<Box>()
            val top=IntArray(box.w){h}
            val bottom=IntArray(box.w)
            for(p in ink){
                val x=p%w-box.l
                top[x]=minOf(top[x],p/w)
                bottom[x]=maxOf(bottom[x],p/w+1)
            }
            var x=0
            while (x<box.w){
                if(bottom[x]==0){x++;continue}
                val left=x
                var y=h; var end=0
                while(x<box.w && bottom[x]>0){
                    y=minOf(y,top[x]);end=maxOf(end,bottom[x]);x++
                }
                if(x-left>=4 && end-y>=5) columns.add(Box(box.l+left,y,box.l+x,end))
            }
            val body = columns.filter { it.w >= 6 && it.h >= it.w && it.w * 2 < box.w + 2 }
            if (body.isEmpty() || box.l == 0 || box.r == w || body.size > 8 ||
                body.maxOf { it.h } < box.h * .34f || body.maxOf { it.h } < body.maxOf { it.w } * 1.65f ||
                body.any { it.h > it.w * 16 }) return@mapNotNull null
            val em = body.maxOf { it.w }
            if (body.maxOf { it.t } - body.minOf { it.t } > em * 3 ||
                body.size == 1 && box.w > body[0].w * 6) return@mapNotNull null
            Balloon(box, body.asReversed())
        }.flatMap { bubble ->
            val parts=bubble.columns
            if (parts.size == 2 && parts[0].l - parts[1].r >= minOf(parts[0].w,parts[1].w) &&
                kotlin.math.abs(parts[0].t - parts[1].t) > parts[0].w) {
                parts.map { Balloon(bubble.paper,listOf(it)) }
            } else listOf(bubble)
        }.sortedBy { it.paper.t }
    }

    /** A vertical prolonged sound mark or dot leader must turn with the writing direction. */
    fun sideways(box: Box, pixels: IntArray, width: Int): Boolean {
        var l=box.r; var r=box.l; var rows=0; var runs=0; var prev=false
        for (y in box.t until box.b) {
            var hit = false
            for (x in box.l until box.r) {
                if (pixels[y*width+x] and 255 >= 157) continue
                l=minOf(l,x);r=maxOf(r,x+1);hit=true
            }
            if(hit) {
                if(!prev) runs++
                rows++
            }
            prev=hit
        }
        return r-l <= box.w*.31f && (runs>=3 || runs==1 && rows>=box.h*.65f)
    }

    /** Printed columns have a nearly constant pitch. Prefer seams through the least ink,
     * including when compression has eliminated all the completely white scanlines. */
    fun cells(box: Box, pixels: IntArray, width: Int, pitch: Float): List<Box> {
        val ink = IntArray(box.h) { y ->
            (box.l until box.r).count { x -> pixels[(box.t+y)*width+x] and 255 < 159 }
        }
        // Widely spaced short exclamations do not follow the dialogue grid.
        if (box.h < box.w*7) {
            val gaps=mutableListOf(0)
            var whites=0
            for ((i,v) in ink.withIndex()){
                if (v==0) whites++ else {
                    if(whites>box.w*.40f) gaps.add(i-whites/2)
                    whites=0
                }
            }
            gaps.add(box.h)
            if (gaps.size>=3 && gaps.zipWithNext().all { (a,b) -> b-a in box.w..box.w*2 }) {
                return gaps.zipWithNext { a,b -> Box(box.l-1,box.t+a,box.r+1,box.t+b) }
            }
        }
        val step = pitch.coerceIn(box.w * .94f, box.w * 1.6f)
        val n = (box.h / step + .66f).toInt().coerceIn(1,16)
        var best = emptyList<Int>()
        var cost = Float.MAX_VALUE
        for (count in maxOf(1,n-1)..minOf(16,n+1)) {
            val gap = (box.h + step * .14f) / count
            val cuts = mutableListOf(0)
            var penalty = 0f
            for (j in 1 until count) {
                val center = gap*j - step * .07f
                fun score(k:Int) = (ink[k-1]+ink[k]).toFloat()/box.w + kotlin.math.abs(k-center)/gap
                val radius = maxOf(1,(gap*.18f).toInt())
                val at = (maxOf(1,center.toInt()-radius)..minOf(box.h-1,center.toInt()+radius+1)).minBy { score(it) }
                cuts.add(at)
                penalty += score(at)
            }
            penalty = penalty/maxOf(1,count-1) + 2.5f*kotlin.math.abs(gap/step-1)
            if(penalty < cost) {
                cuts.add(box.h)
                best = cuts
                cost = penalty
            }
        }
        return best.zipWithNext { a,b -> Box(box.l-1,box.t+a,box.r+1,box.t+b) }
    }
}
