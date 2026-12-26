package com.fittrack.healthbridge

import java.util.PriorityQueue
import kotlin.math.exp
import kotlin.math.sqrt

/** Educational muscle selection tint on indexed artist geometry. Adjacent
 * source subgroups in one selected region share RGB transitions; only its
 * exterior fades to neutral. No geometry, labels, measurements or picks are
 * affected. Built once per imported pack on the existing mesh worker. */
internal object PrivateMuscleGradientStyle {
    private val palette=arrayOf(
        floatArrayOf(.40f,.57f,.59f),floatArrayOf(.69f,.41f,.38f),floatArrayOf(.40f,.55f,.73f),
        floatArrayOf(.70f,.58f,.32f),floatArrayOf(.32f,.67f,.64f),floatArrayOf(.60f,.46f,.75f),
        floatArrayOf(.50f,.66f,.37f),floatArrayOf(.76f,.47f,.28f))
    private val waistPalette=arrayOf(floatArrayOf(.73f,.46f,.48f),floatArrayOf(.38f,.54f,.76f),floatArrayOf(.90f,.69f,.34f))
    private const val EXTERIOR_FADE=.0105f
    private const val COLOR_BLEND=.0055f
    private data class Node(val vertex:Int,val distance:Float):Comparable<Node>{override fun compareTo(other:Node)=distance.compareTo(other.distance)}
    private fun smooth(lo:Float,hi:Float,x:Float):Float{val t=((x-lo)/(hi-lo)).coerceIn(0f,1f);return t*t*(3f-2f*t)}
    private fun component(bytes:ByteArray,index:Int)=(bytes[index].toInt() and 255)/255f
    private fun byte(v:Float)=(v.coerceIn(0f,1f)*255f+.5f).toInt().toByte()
    private class Graph(val offsets:IntArray,val adjacent:IntArray,val lengths:FloatArray){
        fun distances(seeds:BooleanArray,limit:Float):FloatArray{
            val d=FloatArray(seeds.size){Float.POSITIVE_INFINITY};val queue=PriorityQueue<Node>()
            for(i in seeds.indices)if(seeds[i]){d[i]=0f;queue.add(Node(i,0f))}
            while(queue.isNotEmpty()){
                val (i,dist)=queue.remove();if(dist>d[i])continue
                for(e in offsets[i] until offsets[i+1]){
                    val j=adjacent[e];val next=dist+lengths[e]
                    if(next<=limit&&next<d[j]){d[j]=next;queue.add(Node(j,next))}
                }
            };return d
        }
    }
    fun build(points:FloatArray,triangles:IntArray,regions:IntArray,groups:IntArray,waistGuide:ByteArray):ByteArray{
        val n=points.size/3;require(triangles.size==3*regions.size&&groups.size==regions.size&&waistGuide.size==n*4)
        val globalCount=IntArray(n);for(v in triangles)globalCount[v]++
        val waist=HumanBodyMesh.Region.WAIST.ordinal
        val codes=groups.copyOf();val faces=Array(HumanBodyMesh.Region.values().size){ArrayList<Int>()}
        for(i in regions.indices){
            val r=regions[i];if(r==HumanBodyMesh.Region.HEAD.ordinal)continue
            if(r==waist){
                var a=0f;val rgb=FloatArray(3)
                for(k in 0..2){val v=triangles[i*3+k]*4;val w=component(waistGuide,v+3);a+=w;for(c in 0..2)rgb[c]+=component(waistGuide,v+c)*w}
                if(a/3f<=.018f)continue
                var nearest=0;var best=Float.POSITIVE_INFINITY
                for(g in waistPalette.indices){var error=0f;for(c in 0..2){val x=rgb[c]/a-waistPalette[g][c];error+=x*x};if(error<best){best=error;nearest=g}}
                codes[i]=nearest
            }
            faces[r].add(i)
        }
        val result=ByteArray(triangles.size*4)
        for(r in faces.indices){
            val fs=faces[r];if(fs.isEmpty())continue
            val lookup=IntArray(n){-1};val vertices=IntArray(n);var size=0
            for(face in fs)for(k in 0..2){val v=triangles[face*3+k];if(lookup[v]<0){lookup[v]=size;vertices[size++]=v}}
            val incident=IntArray(size);val degree=IntArray(size)
            for(face in fs)for(k in 0..2){val v=lookup[triangles[face*3+k]];incident[v]++;degree[v]+=2}
            val offsets=IntArray(size+1);for(i in 0 until size)offsets[i+1]=offsets[i]+degree[i]
            val cursor=offsets.copyOf();val adjacent=IntArray(offsets[size]);val lengths=FloatArray(offsets[size])
            for(face in fs)for(k in 0..2){
                val a=triangles[face*3+k];val b=triangles[face*3+(k+1)%3];val i=lookup[a];val j=lookup[b]
                val dx=points[a*3]-points[b*3];val dy=points[a*3+1]-points[b*3+1];val dz=points[a*3+2]-points[b*3+2];val length=sqrt(dx*dx+dy*dy+dz*dz)
                var e=cursor[i]++;adjacent[e]=j;lengths[e]=length;e=cursor[j]++;adjacent[e]=i;lengths[e]=length
            }
            val graph=Graph(offsets,adjacent,lengths)
            val outside=BooleanArray(size){incident[it]<globalCount[vertices[it]]}
            val exterior=graph.distances(outside,.025f)
            val accum=FloatArray(size*3);val totals=FloatArray(size)
            val colors=if(r==waist)waistPalette else palette
            for(g in colors.indices){
                val seeds=BooleanArray(size);var present=false
                for(face in fs)if(codes[face]==g){present=true;for(k in 0..2)seeds[lookup[triangles[face*3+k]]]=true}
                if(!present)continue
                val d=graph.distances(seeds,.018f)
                for(i in 0 until size)if(d[i].isFinite()){
                    val x=d[i]/COLOR_BLEND;val w=exp(-x*x);totals[i]+=w;for(c in 0..2)accum[i*3+c]+=colors[g][c]*w
                }
            }
            for(face in fs)for(k in 0..2){
                val corner=face*3+k;val v=triangles[corner];val local=lookup[v];val dst=corner*4
                val weight=totals[local].coerceAtLeast(1e-12f);var opacity=if(outside[local])0f else smooth(0f,EXTERIOR_FADE,exterior[local])
                for(c in 0..2){var color=accum[local*3+c]/weight;if(r==waist)color=.70f*component(waistGuide,v*4+c)+.30f*color;result[dst+c]=byte(color)}
                if(r==waist)opacity*=smooth(.015f,.63f,component(waistGuide,v*4+3))
                result[dst+3]=byte(opacity)
            }
        }
        return result
    }
}
