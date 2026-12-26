package com.fittrack.healthbridge

import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale
import kotlin.math.abs

/** Display names for the same 20 cards used by Measure. No new history is stored. */
internal enum class BodyTrendMetric(
    val title:String,val icon:String,val unit:String="",val rawKey:String?=null,val detail:String?=null,
    val categories:List<String> = emptyList()
){
    WEIGHT("Weight","Weight","kg","Weight"),
    BMI("BMI","BMI",rawKey="BMI"),
    BFR("BFR","Body fat","%","Body fat"),
    BODY_WATER("Body Water","Body water","%","Body water"),
    BONE_MASS("Bone Mass","Bone mass","kg","Bone mass"),
    BMR("BMR","BMR","kcal/day","BMR"),
    PROTEIN_RATE("Protein Rate","Protein","%","Protein"),
    PHYSICAL_AGE("Physical Age","Body age","yr","Body age"),
    VISCERAL_FAT("Visceral Fat Index","Visceral fat index",rawKey="Visceral fat index"),
    SUBCUTANEOUS_FAT("Subcutaneous Fat","Subcutaneous fat","%","Subcutaneous fat"),
    FAT_MASS("Fat Mass","Body fat","kg",detail="Calculated from co-observed weight × BFR"),
    PROTEIN_MASS("Protein Mass","Protein","kg",detail="Calculated from co-observed weight × protein rate"),
    OBESITY_LEVEL("Obesity Level","BMI",detail="Adult BMI category, not a diagnosis",categories=listOf("Underweight","Normal","Overweight","Class I","Class II","Class III")),
    BODY_TYPE("Body Type","BMI",detail="Adult BMI category, not a measured body type",categories=listOf("Underweight","Normal","Overweight")),
    OBESITY_INDEX("Obesity Index","BMI","%",detail="Estimated vs. BMI 22 reference; not a scale reading or target"),
    MUSCLE_RATE("Muscle Rate","Muscle","%",detail="Scale rate (calculated from muscle mass for sample observations)"),
    MUSCLE_MASS("Muscle Mass","Muscle","kg",detail="Calculated from co-observed weight × muscle rate (sample data already in kg)"),
    STANDARD_WEIGHT("Standard Weight","Weight","kg",detail="Estimated using BMI 22 reference; not a personalized target"),
    WEIGHT_CONTROL("Weight Control","Weight","kg",detail="Estimated reference weight minus recorded weight; not a recommendation"),
    LEAN_MASS("Lean Body Mass","Muscle","kg",detail="Calculated from co-observed weight minus fat mass"),
    MANUAL_WEIGHT("Manual weight","Weight","kg","Manual weight");
    val isCategory:Boolean get()=categories.isNotEmpty()
    companion object {
        val cards:List<BodyTrendMetric> get()=entries.filter{it!=MANUAL_WEIGHT}
        fun fromKey(key:String):BodyTrendMetric=entries.firstOrNull{it.title.equals(key,true)}
            ?:entries.firstOrNull{it.rawKey?.equals(key,true)==true}
            ?:if(key.equals("Muscle",true))MUSCLE_RATE else WEIGHT
    }
}

/** Category values are ordinal plot positions only; the chart labels show the actual
 * classification text and do not imply a measured numeric body type. */
internal fun bodyTrendPoints(
    metric:BodyTrendMetric,scale:List<ScaleEntry>,manual:List<LocalLog>,
    adultProfile:Boolean,muscleValuesAreMass:Boolean
):List<MeasurementPoint>{
    metric.rawKey?.let{return measurementTrendPoints(scale,manual,it)}
    return scale.mapNotNull{entry->
        val date=entry.date?:return@mapNotNull null
        val fields=deriveMeasureComposition(entry,adultProfile,muscleValuesAreMass)
        val value=when(metric){
            BodyTrendMetric.FAT_MASS->fields.fatMass
            BodyTrendMetric.PROTEIN_MASS->fields.proteinMass
            BodyTrendMetric.OBESITY_LEVEL->fields.obesityLevel?.let{metric.categories.indexOf(it).takeIf{index->index>=0}?.toDouble()}
            BodyTrendMetric.BODY_TYPE->fields.bodyType?.let{metric.categories.indexOf(it).takeIf{index->index>=0}?.toDouble()}
            BodyTrendMetric.OBESITY_INDEX->fields.obesityIndex
            BodyTrendMetric.MUSCLE_RATE->fields.muscleRate
            BodyTrendMetric.MUSCLE_MASS->fields.muscleMass
            BodyTrendMetric.STANDARD_WEIGHT->fields.standardWeight
            BodyTrendMetric.WEIGHT_CONTROL->fields.weightControl
            BodyTrendMetric.LEAN_MASS->fields.leanBodyMass
            else->null
        }?.takeIf{it.isFinite()}?:return@mapNotNull null
        MeasurementPoint(date,scaleDateTime(entry.timestamp)?.toLocalTime(),value,entry.timestamp)
    }.sortedWith(compareBy<MeasurementPoint>{it.date}.thenBy{it.time?:LocalTime.MIN}.thenBy{it.order})
}

internal fun bodyTrendValue(metric:BodyTrendMetric,value:Double,demo:Boolean):String{
    if(metric.isCategory)return metric.categories.getOrNull(value.toInt())?:"—"
    metric.rawKey?.let{return if(demo)MeasureReferenceFixture.value(it,value) else measurementValue(it,value)}
    return String.format(Locale.US,"%.1f",value)+(if(metric.unit.isEmpty())"" else " "+metric.unit)
}

/**
 * A presentation delta is absent for unchanged values. Percent-valued metrics
 * report percentage points, not a relative percentage or a second estimate.
 */
internal fun bodyTrendChange(metric:BodyTrendMetric,latest:Double,prior:Double,demo:Boolean):String?{
    if(!latest.isFinite()||!prior.isFinite()||abs(latest-prior)<1e-9)return null
    if(metric.isCategory){
        val before=metric.categories.getOrNull(prior.toInt())?:return null
        val after=metric.categories.getOrNull(latest.toInt())?:return null
        return if(before==after)null else "Was $before"
    }
    val diff=abs(latest-prior)
    val rendered=bodyTrendValue(metric,diff,demo)
    // A small nonzero derived delta must not display as a misleading arrow
    // followed by zero. Increase precision only as much as needed.
    val numeric=rendered.substringBefore(' ').toDoubleOrNull()
    if(numeric==0.0){
        val decimals=(1..8).firstOrNull{String.format(Locale.US,"%.${it}f",diff).toDouble()>0.0}?:return null
        val unit=rendered.substringAfter(' ',"").let{if(it=="%")"pp" else it}
        return (if(latest>prior)"↑ +" else "↓ −")+String.format(Locale.US,"%.${decimals}f",diff)+(if(unit.isEmpty())"" else " $unit")
    }
    metric.rawKey?.let{return if(demo)MeasureReferenceFixture.change(it,latest,prior) else measurementChange(it,latest,prior)}
    return (if(latest>prior)"↑ +" else "↓ −")+rendered.replace(" %"," pp")
}

internal fun bodyTrendSpokenChange(change:String):String=change.replace(" pp"," percentage points")

internal enum class BodyTrendTone { IMPROVEMENT, SETBACK, NEUTRAL }

/**
 * Use one tone policy for range chips and last-reading cards. Weight is judged
 * against the user's configured target, BMI and its derived categories against
 * adult screening ranges. Other vendor estimates (fat/water/muscle rates,
 * BMR, mass, reference-weight estimates) have no reliable personalized safe
 * bounds here and must show a directional arrow without a health judgement.
 */
internal fun bodyTrendTone(
    metric:BodyTrendMetric,latest:Double,prior:Double,profileAge:Int,target:Double?
):BodyTrendTone{
    if(!latest.isFinite()||!prior.isFinite()||abs(latest-prior)<1e-9)return BodyTrendTone.NEUTRAL
    val improvement=when(metric){
        BodyTrendMetric.WEIGHT,BodyTrendMetric.MANUAL_WEIGHT->{
            val goal=target?.takeIf{it.isFinite()&&it>0}?:return BodyTrendTone.NEUTRAL
            if(latest<=0||prior<=0)return BodyTrendTone.NEUTRAL
            abs(prior-goal)-abs(latest-goal)
        }
        BodyTrendMetric.BMI->{
            if(profileAge<20||latest<=0||prior<=0)return BodyTrendTone.NEUTRAL
            fun distance(v:Double)=when{
                v<18.5->18.5-v
                v>=25.0->v-24.9
                else->0.0
            }
            distance(prior)-distance(latest)
        }
        BodyTrendMetric.OBESITY_LEVEL,BodyTrendMetric.BODY_TYPE->{
            if(profileAge<20||latest!=latest.toInt().toDouble()||prior!=prior.toInt().toDouble()||
                latest.toInt() !in metric.categories.indices||prior.toInt() !in metric.categories.indices)return BodyTrendTone.NEUTRAL
            val normal=metric.categories.indexOf("Normal")
            abs(prior-normal)-abs(latest-normal)
        }
        else->return BodyTrendTone.NEUTRAL
    }
    return when{
        improvement>1e-9->BodyTrendTone.IMPROVEMENT
        improvement< -1e-9->BodyTrendTone.SETBACK
        else->BodyTrendTone.NEUTRAL
    }
}

/** The custom range is inclusive at both ends; no data outside the range is synthesized. */
internal fun bodyTrendRange(points:List<MeasurementPoint>,rangeEnd:LocalDate,days:Int,custom:Pair<LocalDate,LocalDate>?):List<MeasurementPoint> =
    if(custom==null)measurementRange(points,rangeEnd,days)
    else points.filter{!it.date.isBefore(custom.first)&&!it.date.isAfter(custom.second)}
