package com.fittrack.healthbridge

/** One manual record's supported editable fields. Blank macro fields stay unknown. */
internal object ManualLogEdit {
    data class Field(val key:String,val label:String,val max:Double?=null)
    data class Draft(val title:String,val changes:Map<String,Double?>,val changed:Boolean)
    fun fields(kind:String):List<Field> = when(kind){
        "food"->listOf(Field("calories","Energy (kcal)"),Field("protein","Protein (g)"),Field("carbs","Carbohydrates (g)"),Field("fat","Fat (g)"))
        "water"->listOf(Field("water","Water (L)"))
        "exercise"->listOf(Field("exerciseMinutes","Duration (minutes)",1440.0))
        "sleep"->listOf(Field("sleepHours","Hours",24.0))
        "weight"->listOf(Field("manualWeight","Weight (kg)",500.0))
        else->emptyList()
    }
    fun hasName(kind:String)=kind=="food"||kind=="exercise"
    fun draft(log:LocalLog,rawTitle:String,inputs:Map<String,String>):Draft?{
        val fields=fields(log.kind)
        if(fields.isEmpty())return null
        val title=if(hasName(log.kind)&&rawTitle!=log.title)rawTitle.trim() else log.title
        if(title.isBlank())return null
        val values=linkedMapOf<String,Double?>()
        for(field in fields){
            val raw=inputs[field.key]?.trim().orEmpty()
            if(raw.isBlank()){
                if(log.kind!="food")return null
                values[field.key]=null
                continue
            }
            val n=raw.replace(',','.').toDoubleOrNull()?:return null
            if(!n.isFinite()||n<0||(log.kind!="food"&&n<=0)||(field.max!=null&&n>field.max))return null
            values[field.key]=n
        }
        if(values.values.all{it==null})return null
        val changes=values.filter{(key,value)->
            val old=log.values[key]
            if(old==null||value==null)old!=value else old.toDouble()!=value.toDouble()
        }
        return Draft(title,changes,title!=log.title||changes.isNotEmpty())
    }
}
