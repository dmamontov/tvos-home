package com.dmamontov.tvoshome

import com.dmamontov.tvoshome.ChangeSet.Change
import com.dmamontov.tvoshome.ChangeSet.State

object OptimizerTest {
    private class Target : ChangeSet.Device {
        val values=mutableMapOf("package" to "0", "other" to "3")
        var calls=0
        var writable=true
        var connected=true
        var rejected=false
        var drop=false
        var drift=false
        override fun matches(device:String,user:Int)=connected && device=="nino" && user==10
        override fun allowed(entry:Change,undo:Boolean)=writable
        override fun read(key:String)=if(connected) values[key] else null
        override fun write(key:String,value:String) {
            calls++
            if (!rejected) values[key]=if(drift) "2" else value
            if (drop) { connected=false; error("connection lost") }
        }
    }

    @JvmStatic fun main(args:Array<String>) {
        val op=OptimizerPolicy
        val device=Target()
        val item=Change("package","0","3")
        val other=Change("other","0","3")
        val plan=ChangeSet("nino",10,123,listOf(item,other))
        val all=setOf("package","other")
        val journal=mutableListOf<State>()
        val store="com.android.vending"
        val voice="com.google.android.katniss"
        val gms="com.google.android.gms"
        val installed=mapOf(voice to true, store to false, gms to true, "$voice.fake" to true)
        fun run(undo:Boolean=false) = plan.run(device,undo,all) { journal.add(item.state) }
        if (!NativeCore.READY) {
            check(op.googleChoices(installed).isEmpty())
            check(!op.eligible(voice,emptyList(),setOf(voice),installed))
            check(runCatching { run() }.isFailure && device.calls==0)
            println("Optimizer read-only without native rules OK")
            return
        }
        check(op.googleChoices(installed)==listOf(store,voice))
        check(op.googleChoices(emptyMap()).isEmpty())
        check(op.googleChoices(mapOf(gms to true,"com.android.quicksearchbox" to true)).isEmpty())
        check(op.group("com.google.android.googlequicksearchbox")==op.SEARCH_ASSISTANT)
        check(op.group("com.google.android.apps.googleassistant")==op.ASSISTANT)
        check(op.group("com.google.android.tv.assistant")==op.ASSISTANT_HELPER)
        check(op.group(voice)==op.SEARCH_ASSISTANT && op.group(store)==op.PLAY_STORE)
        check(op.eligible(voice,emptyList(),setOf(voice),installed))
        check(!op.eligible(voice,listOf(voice),emptySet(),installed))
        check(!op.eligible(store,listOf(store),setOf(store),installed))
        check(!op.eligible(voice,listOf(voice),setOf(voice),emptyMap()))
        check(!op.eligible(gms,listOf(gms),setOf(gms),installed))
        val ads="com.google.android.tvrecommendations"
        val live=installed+mapOf(store to true,ads to true)
        check(!op.eligible(ads,emptyList(),setOf(ads),live))
        check(op.eligible(ads,listOf(ads),setOf(ads),live))
        val googleTarget=Target()
        googleTarget.values.putAll(mapOf(store to "1",voice to "0",gms to "0"))
        val chosen=setOf(store,voice)
        val changes=live.keys.filter { op.eligible(it,emptyList(),chosen,live) }
            .map { Change(it,googleTarget.values.getValue(it),"3") }
        val googlePlan=ChangeSet("nino",10,321,changes)
        googlePlan.run(googleTarget,false,chosen) {}
        check(googleTarget.calls==2 && chosen.all { googleTarget.values[it]=="3" })
        googlePlan.run(googleTarget,true,setOf(voice)) {}
        check(googleTarget.values[voice]=="0" && googleTarget.values[store]=="3")
        googlePlan.run(googleTarget,true,chosen) {}
        check(googleTarget.calls==4 && googleTarget.values[store]=="1" && googleTarget.values[gms]=="0")
        println("Optional Google packages, combined search, explicit selection, selective undo OK")
        check(op.group("com.dmamontov.tvoshome")==op.PROTECTED)
        check(op.group("com.google.android.marvin.talkback")==4)
        check(op.group("com.android.systemui")==4 && op.group("com.unknown.app")==0)
        check(op.group("com.google.android.tvrecommendations")==1)
        check(op.group("com.miui.tv.analytics")==2)
        check(op.group("com.mitv.dream; reboot")==4)
        check(op.confidence(true,true,true,true,true,true,false,22,23,true)==2)
        for (n in 0..8) {
            check(op.confidence(n!=0,n!=1,n!=2,n!=3,n!=4,n!=5,n==6,if(n==7) 2 else 22,23,n!=8)<2)
        }
        check(op.capability(true,true,false,false)==0)
        check(op.capability(true,false,false,false)==1)
        check(op.capability(true,false,true,false)==2)
        check(op.capability(false,true,false,false)==3)
        check(op.capability(true,true,true,true)==4)
        val root=java.io.File("build/catalog/cleanyourtv")
        val metadata=root.resolve("devices.tsv").readLines().associate {
            val (slug,brand,os)=it.split('\t')
            slug to (brand to os)
        }
        val models=root.resolve("index.txt").readLines().map {
            val (slug,title,header,packages)=it.split('\t')
            CleanYourTv.ModelEntry(slug,title,header,packages.split(','))
        }
        val nino=models.single { it.slug=="xiaomi-mitv-mssp1" }
        val info=TVCompatibility.Hardware("Xiaomi","Xiaomi","MiTV-MSSP1","nino","nino",28,"9","PI.5925 release-keys")
        val present=nino.packages.dropLast(1).associateWith { false }
        check(TVCompatibility(models,metadata,info).supported(nino,present))
        for (other in listOf(info.copy(display="PI.5926"),info.copy(board="amelie"),info.copy(product="unknown"),
            info.copy(sdk=29),info.copy(release="11"),info.copy(model="MiTV-MSSP10"),info.copy(brand="Unknown"))) {
            check(!TVCompatibility(models,metadata,other).supported(nino,present))
        }
        check(!TVCompatibility(models+nino,metadata,info).supported(nino,present))
        run()
        check(journal.take(2)==listOf(State.WRITING,State.APPLIED))
        check(other.state==State.SKIPPED && device.calls==1)
        run()
        check(device.calls==1)
        run(true)
        check(item.state==State.UNDONE && device.values["package"]=="0" && device.values["other"]=="3")
        item.state=State.PLANNED
        device.rejected=true
        run()
        check(item.state==State.FAILED)
        device.rejected=false
        device.drop=true
        check(runCatching { run() }.isFailure && item.state==State.UNKNOWN)
        check(device.calls==4)
        device.connected=true
        device.drop=false
        run()
        check(item.state==State.APPLIED && device.calls==4)
        device.values["package"]="2"
        run(true)
        check(device.calls==4 && item.state==State.CONFLICT)
        device.writable=false
        device.values["package"]="0"
        item.state=State.PLANNED
        run()
        check(device.calls==4 && item.state==State.SKIPPED)
        device.writable=true
        item.state=State.PLANNED
        check(runCatching { plan.run(device,false,all) { error("storage full") } }.isFailure && device.calls==4)
        check(runCatching { ChangeSet("changed",10,1,listOf(item)).run(device,false,all) {} }.isFailure)
        check(runCatching { ChangeSet("nino",0,1,listOf(item)).run(device,false,all) {} }.isFailure)
        println("Optimizer firmware, access, pre-disabled, retry, interruption, ownership, rollback OK")
    }
}
