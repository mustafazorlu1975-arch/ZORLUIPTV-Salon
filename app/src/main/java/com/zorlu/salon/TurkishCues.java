package com.zorlu.salon;

import android.app.Activity;
import android.icu.util.ULocale;
import android.os.CancellationSignal;
import android.view.translation.*;
import android.widget.Toast;
import androidx.media3.common.Player;
import androidx.media3.common.text.Cue;
import androidx.media3.common.text.CueGroup;
import androidx.media3.ui.SubtitleView;
import java.util.ArrayList;
import java.util.List;

@android.annotation.TargetApi(31)
final class TurkishCues implements Player.Listener {
    private final Activity host;
    private final Player player;
    private final SubtitleView view;
    private Translator translator;
    private CancellationSignal pending;
    private long generation;
    private boolean closed, warned;
    TurkishCues(Activity host, Player player, SubtitleView view){
        this.host=host;this.player=player;this.view=view;
    }
    void start(String code){
        try {
            TranslationManager manager=host.getSystemService(TranslationManager.class);
            if(manager==null || view==null){unavailable();return;}
            TranslationContext context=new TranslationContext.Builder(
                new TranslationSpec(new ULocale(code),TranslationSpec.DATA_FORMAT_TEXT),
                new TranslationSpec(new ULocale("tr"),TranslationSpec.DATA_FORMAT_TEXT)).build();
            manager.createOnDeviceTranslator(context,host.getMainExecutor(),session->{
                if(closed){if(session!=null)session.destroy();return;}
                if(session==null){unavailable();return;}
                translator=session;
                player.addListener(this);
                toast("Türkçe çeviri açık. Metin altyazısını seçin.");
                onCues(player.getCurrentCues());
            });
            view.postDelayed(()->{if(!closed && translator==null)unavailable();},12000);
        } catch(RuntimeException e){unavailable();}
    }
    private void toast(String s){Toast.makeText(host,s,Toast.LENGTH_LONG).show();}
    private void unavailable(){
        toast("Bu cihazda seçilen dil için çeviri kullanılamıyor. Özgün altyazı korunuyor.");
        stop();
    }
    void stop(){
        if(closed)return;
        closed=true;
        generation++;
        if(pending!=null)pending.cancel();
        player.removeListener(this);
        if(translator!=null)translator.destroy();
        if(view!=null)view.setCues(player.getCurrentCues().cues);
    }
    @Override public void onCues(CueGroup group){
        if(closed)return;
        long token=++generation;
        if(pending!=null)pending.cancel();
        List<Cue> original=group.cues;
        view.setCues(original);
        ArrayList<TranslationRequestValue> values=new ArrayList<>();
        ArrayList<Integer> indices=new ArrayList<>();
        for(int i=0;i<original.size();i++){
            CharSequence text=original.get(i).text;
            if(text!=null && text.length()>0){
                values.add(TranslationRequestValue.forText(text.toString()));
                indices.add(i);
            }
        }
        if(values.isEmpty())return;
        pending=new CancellationSignal();
        try{
            TranslationRequest request=new TranslationRequest.Builder().setTranslationRequestValues(values).build();
            translator.translate(request,pending,host.getMainExecutor(),response->{
                if(closed || token!=generation)return;
                if(response==null || response.getTranslationStatus()!=TranslationResponse.TRANSLATION_STATUS_SUCCESS){warn();return;}
                ArrayList<Cue> out=new ArrayList<>(original);
                for(int j=0;j<indices.size();j++){
                    TranslationResponseValue v=response.getTranslationResponseValues().get(j);
                    if(v==null || v.getStatusCode()!=TranslationResponseValue.STATUS_SUCCESS || v.getText()==null || v.getText().length()==0){warn();continue;}
                    int index=indices.get(j);
                    out.set(index,original.get(index).buildUpon().setText(v.getText()).build());
                }
                view.setCues(out);
            });
        }catch(RuntimeException e){warn();}
    }
    private void warn(){
        if(!warned){warned=true;toast("Çevrilemeyen satırlar özgün dilinde gösterilecek.");}
    }
}