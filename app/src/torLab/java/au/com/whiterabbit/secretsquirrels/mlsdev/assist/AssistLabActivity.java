package au.com.whiterabbit.secretsquirrels.mlsdev.assist;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.hardware.*;
import android.location.*;
import android.net.Uri;
import android.os.*;
import android.speech.*;
import android.speech.tts.*;
import android.view.*;
import android.widget.*;
import au.com.whiterabbit.secretsquirrels.mlsdev.transparency.Transparency;
import java.util.*;
import org.json.JSONObject;

/** Unexported foreground dry run. No radio, phone call, SMS, networking or real dispatch. */
public final class AssistLabActivity extends Activity implements SensorEventListener, LocationListener {
    private LinearLayout col;
    private TextView clock,location,hint;
    private final Handler h=new Handler(Looper.getMainLooper());
    private final Assist.Motion motion=new Assist.Motion();
    private final String[] keys={"Dad","Mum","Partner","Friend"};
    private final List<String> contacts=new ArrayList<>();
    private ProfileStore store;
    private JSONObject prefs;
    private Assist.Flow flow;
    private Pickup pickup;
    private Assist.Fix gps;
    private SensorManager sensors;
    private LocationManager loc;
    private SpeechRecognizer sr;
    private TextToSpeech tts;
    private boolean speakingReady,resumed,home,monitoring,locked;
    private int epoch;
    private long pickupEnd;
    private int px(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private long now(){return System.currentTimeMillis()/1000;}
    private long mono(){return SystemClock.elapsedRealtime();}
    private boolean flag(String k){return prefs.optBoolean(k,false);}
    private boolean permission(String p){return checkSelfPermission(p)==PackageManager.PERMISSION_GRANTED;}
    private TextView text(String s){
        TextView t=new TextView(this);t.setText(s);t.setTextSize(19);t.setTextColor(0xfff3f4f6);
        t.setPadding(0,px(8),0,px(8));col.addView(t);return t;
    }
    private void button(String s,Runnable f){
        Button b=new Button(this);b.setText(s);b.setTextSize(18);b.setAllCaps(false);b.setMinHeight(px(60));
        b.setOnClickListener(v->f.run());col.addView(b);
    }
    private CheckBox check(String label,boolean value){
        CheckBox c=new CheckBox(this);c.setText(label);c.setTextColor(Color.WHITE);c.setTextSize(17);
        c.setChecked(value);c.setMinHeight(px(52));col.addView(c);return c;
    }
    private EditText field(String label,String value){
        text(label); EditText e=new EditText(this);e.setTextColor(Color.WHITE);e.setSingleLine(true);
        e.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        e.setText(value);e.setSaveEnabled(false);e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        col.addView(e);return e;
    }
    private void page(String title){
        stopAudio(); home=false;clock=location=hint=null;
        ScrollView scroll=new ScrollView(this);scroll.setBackgroundColor(0xff111b29);
        col=new LinearLayout(this);col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(px(20),px(18),px(20),px(24));scroll.addView(col);setContentView(scroll);
        scroll.setOnApplyWindowInsetsListener((v,i)->{
            v.setPadding(i.getSystemWindowInsetLeft(),i.getSystemWindowInsetTop(),i.getSystemWindowInsetRight(),i.getSystemWindowInsetBottom());return i;});
        text("SECRET SQUIRREL  /  TEST ONLY").setTextColor(0xffffca67);
        text(title).setTextSize(27);
        text("No messages sent. No monitoring service. In Australia call 000 for emergencies.").setTextSize(16);
    }
    @Override protected void onCreate(Bundle b){
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        sensors=getSystemService(SensorManager.class);loc=getSystemService(LocationManager.class);
        store=new ProfileStore(this);load();
        tts=new TextToSpeech(this,status->h.post(()->{
            if(tts==null || status!=TextToSpeech.SUCCESS)return;
            try{
                for(Voice v:tts.getVoices())if(!v.isNetworkConnectionRequired() && "en".equals(v.getLocale().getLanguage())
                    && !v.getFeatures().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)
                    && tts.setVoice(v)==TextToSpeech.SUCCESS){speakingReady=true;break;}
            }catch(RuntimeException ignored){speakingReady=false;}
        }));
        menu();
    }
    private void load(){
        contacts.clear();
        try{
            prefs=store.read();
            for(int i=0;i<keys.length;i++)if(!prefs.optString("c"+i).isEmpty())contacts.add(prefs.optString("c"+i));
            locked=false;
        }catch(Exception e){prefs=new JSONObject();locked=true;}
    }
    private void menu(){
        flow=null;pickup=null;stopGps();page("Assistance");home=true;
        if(locked){text("Profile unavailable. Existing data preserved. Close and retry or reset.");reset();return;}
        button("Trusted contacts & settings",this::settings);
        if(!contacts.isEmpty()){
            text("Emergency test group · "+String.join(", ",contacts));
            button("Start emergency check",()->new AlertDialog.Builder(this).setMessage(
                "Start a simulated check for all listed contacts? "+(flag("manual")?"No recognised answer within 60 seconds creates an unconfirmed local test.":"No automatic escalation.")
                +"\n\n"+Transparency.info(Transparency.Feature.EMERGENCY_ASSISTANCE,
                    Transparency.InstalledBuild.TOR_LAB).text)
                .setPositiveButton("Start test",(d,i)->start(false)).setNegativeButton("Cancel",null).show());
            button("Need a lift",()->{pickup=new Pickup(contacts);pickupEnd=mono()+120000;ask();});
            button("Simulate possible fall",()->{if(flag("fall")) start(true);else note("Fall checks are off");});
        }else text("Add trusted test contacts first. Use aliases and synthetic data.");
        button("Public SOS · preview only",this::publicPage);
        button("Safety & privacy information",()->startActivity(new android.content.Intent(this,
            au.com.whiterabbit.secretsquirrels.mlsdev.transparency.TransparencyActivity.class)));
        button("Permissions for optional voice and GPS",()->requestPermissions(new String[]{
            Manifest.permission.RECORD_AUDIO,Manifest.permission.ACCESS_COARSE_LOCATION,Manifest.permission.ACCESS_FINE_LOCATION},4));
        hint=text("");monitor();
    }
    private void reset(){button("Delete local test profile",()->new AlertDialog.Builder(this)
        .setMessage("Erase this lab profile?").setPositiveButton("Erase",(d,i)->{
            try{store.clear();load();menu();}catch(Exception e){note("Could not erase");}
        }).setNegativeButton("Cancel",null).show());}
    private void settings(){
        pauseMotion();page("Trusted contacts");
        text("Enter up to four distinct test aliases. Every saved person receives a separate simulated emergency request. Pickup goes to one.");
        EditText[] names=new EditText[4];
        for(int i=0;i<4;i++)names[i]=field("Contact "+(i+1)+" · e.g. "+keys[i],prefs.optString("c"+i));
        EditText phone=field("Optional own callback · international +digits",prefs.optString("phone"));
        String[] ids={"gps","cb","mob","speech","hearing","voice","fall","manual","autoFall"};
        String[] labels={"Share a fresh location with emergency contacts","Share callback with emergency contacts",
            "Mobility assistance","Speech assistance","Hearing assistance","Read prompts aloud and listen locally",
            "Possible fall check while this screen’s main menu is visible",
            "Manual SOS · simulate unconfirmed alert after 60 s without a recognised answer",
            "Possible fall · separately allow the same timed test alert"};
        CheckBox[] opts=new CheckBox[ids.length];
        for(int i=0;i<ids.length;i++)opts[i]=check(labels[i],flag(ids[i]));
        text("A dropped phone can trigger this test. It can also miss a fall. No background coverage.");
        button("Save choices",()->{
            try{
                JSONObject p=new JSONObject();Set<String> used=new HashSet<>();
                for(int i=0;i<4;i++){
                    String n=names[i].getText().toString().trim();
                    if(!n.isEmpty()){
                        Assist.require(n.matches("[\\p{L}0-9 _-]{1,32}")&&used.add(n.toLowerCase(Locale.ROOT))
                            &&!Arrays.asList("no","cancel","emergency").contains(n.toLowerCase(Locale.ROOT)));
                        p.put("c"+i,n);
                    }
                }
                String num=phone.getText().toString().trim();
                Assist.require((num.isEmpty()&&!opts[1].isChecked()) || num.matches("[+][1-9][0-9]{6,14}"));
                p.put("phone",num);
                for(int i=0;i<ids.length;i++)p.put(ids[i],opts[i].isChecked());
                Assist.require(!opts[8].isChecked() || opts[6].isChecked());
                Assist.require(!used.isEmpty()||!(opts[6].isChecked()||opts[7].isChecked()||opts[8].isChecked()));
                for(Transparency.Feature feature:Transparency.Feature.values())
                    if(prefs.optBoolean("ack_"+feature.name(),false))p.put("ack_"+feature.name(),true);
                List<Transparency.Feature> needs=new ArrayList<>();
                boolean oldGps=flag("gps"),oldFall=flag("fall")||flag("autoFall");
                boolean oldEscalation=flag("manual")||flag("autoFall");
                if(opts[0].isChecked()&&!oldGps&&!prefs.optBoolean("ack_LOCATION",false))
                    needs.add(Transparency.Feature.LOCATION);
                if((opts[6].isChecked()||opts[8].isChecked())&&!oldFall
                    &&!prefs.optBoolean("ack_FALL_DETECTION",false))
                    needs.add(Transparency.Feature.FALL_DETECTION);
                if((opts[7].isChecked()||opts[8].isChecked())&&!oldEscalation
                    &&!prefs.optBoolean("ack_EMERGENCY_ASSISTANCE",false))
                    needs.add(Transparency.Feature.EMERGENCY_ASSISTANCE);
                if(needs.isEmpty())saveChoices(p);else confirmChoices(p,needs,0);
            }catch(Exception e){note("Check distinct aliases, callback and fall options. Settings could not be saved.");}
        });
        button("Discard",this::menu);reset();
    }
    private void saveChoices(JSONObject p){
        try{store.save(p);load();menu();}
        catch(Exception e){note("Check distinct aliases, callback and fall options. Settings could not be saved.");}
    }
    private void confirmChoices(JSONObject p,List<Transparency.Feature> needs,int index){
        if(index>=needs.size()){saveChoices(p);return;}
        Transparency.Feature feature=needs.get(index);
        Transparency.Disclosure disclosure=Transparency.info(feature,Transparency.InstalledBuild.TOR_LAB);
        new AlertDialog.Builder(this).setTitle(disclosure.label).setMessage(disclosure.dialogText())
            .setNegativeButton("Cancel",null)
            .setPositiveButton("I understand - enable",(d,w)->{
                try{p.put("ack_"+feature.name(),true);}catch(Exception ignored){}
                confirmChoices(p,needs,index+1);
            }).show();
    }
    private void note(String s){Toast.makeText(this,s,Toast.LENGTH_LONG).show();}
    private void publicPage(){
        pauseMotion();page("Public alert simulator");
        text("Unencrypted and unverified. Anyone nearby could read it. No contacts, callback or medical profile included.");
        text(Transparency.info(Transparency.Feature.PUBLIC_EMERGENCY,
            Transparency.InstalledBuild.TOR_LAB).text);
        EditText cap=field("Usable text bytes after link overhead","45");
        cap.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        CheckBox share=check("Include current coordinates in this preview",false);
        location=text("");TextView preview=text("");
        share.setOnCheckedChangeListener((b,on)->{preview.setText("");if(on)startGps();else stopGps();});
        for(Assist.Kind k:Assist.Kind.values())if(k!=Assist.Kind.PICKUP)button("Preview "+k,()->{
            if(share.isChecked()&&!Pickup.fresh(gps,now())){preview.setText("No fresh GPS. Wait or untick location.");return;}
            String msg;
            try{msg=PublicTest.preview(k,share.isChecked()?gps:null,now(),Integer.parseInt(cap.getText().toString()));}
            catch(IllegalArgumentException e){preview.setText("Unavailable capacity or message too large. No data removed.");return;}
            preview.setText("TEST ONLY · "+msg+" · "+msg.length()+" ASCII bytes before link framing");
        });
        button("Close",this::menu);
    }
    private void start(boolean fall){
        pauseMotion();flow=new Assist.Flow();flow.begin(fall,flag("fall"),flag("manual"),flag("autoFall"),!contacts.isEmpty(),mono());
        if(flag("gps"))startGps();ask();
    }
    private void ask(){
        boolean lift=pickup!=null;
        String q=lift?pickup.question():flow.question();
        if(lift && pickup.step==Pickup.Step.WHO)q+=" "+String.join(", ",contacts)+".";
        page(lift?"Pickup · private":"Emergency check");
        clock=text("");clock.setTextColor(0xffffca67);
        button("Cancel · I’m safe",this::menu);
        if(!lift)button("Get help now (skip remaining questions)",()->{if(flow!=null){flow.sendButton(mono());finishFlow();}});
        text(q).setTextSize(23);
        if(!lift)text("Test recipients · "+String.join(", ",contacts));
        else if(!pickup.to.isEmpty())text("Only "+pickup.to+" will be selected. Location included.");
        if(lift && pickup.step==Pickup.Step.POINT && gps==null)startGps();
        location=text("");updateLocation();
        String[] choices;
        if(lift)choices=pickup.choices();
        else switch(flow.state()){
            case CHECK: choices=new String[]{"Yes","No"};break;
            case TYPE: choices=new String[]{"Medical","Fall","Fire","Stranded","SOS"};break;
            case COUNT: choices=new String[]{"Unknown","1","2","3","4","5","6","7","8","9"};break;
            default: choices=new String[]{"Send alert","Change"};
        }
        for(String s:choices)button(s,()->answer(s));
        hint=text("Touch controls always available.");
        if(flag("voice")){
            button("Listen again",()->{stopAudio();listen(epoch);});
            prompt(q);
        }
    }
    private void answer(String s){
        if(pickup!=null){
            if(mono()>=pickupEnd){menu();return;}
            if(pickup.step==Pickup.Step.POINT && s.equalsIgnoreCase("refresh")){stopGps();ask();return;}
            boolean ok=pickup.answer(s,gps,now());
            if(pickup.step==Pickup.Step.CANCELLED || pickup.step==Pickup.Step.OFFER_HELP){menu();return;}
            if(pickup.step==Pickup.Step.READY){finishFlow();return;}
            if(ok||pickup.step==Pickup.Step.POINT){ask();return;}
        }else if(flow!=null){
            boolean ok=flow.answer(s,mono());
            if(!flow.active()){finishFlow();return;}
            if(ok){ask();return;}
        }
        if(hint!=null)hint.setText("No match. Tap an answer or listen again.");
    }
    private void finishFlow(){
        boolean lift=pickup!=null;
        if(!lift && !flow.ready()){menu();note("Closed without an alert");return;}
        long t=now();
        Assist.Fix f=lift?pickup.fix:(flag("gps")&&Pickup.fresh(gps,t)?gps:null);
        if(lift&&!Pickup.fresh(f,t)){menu();note("Location expired. Please choose a new point.");return;}
        int needs=lift?0:(flag("mob")?1:0)|(flag("speech")?2:0)|(flag("hearing")?4:0);
        Assist.Alert a=new Assist.Alert(lift?Assist.Kind.PICKUP:flow.kind(),lift?0:flow.people(),needs,
            lift||flow.state()==Assist.Stage.CONFIRMED,Assist.RANDOM.nextLong(),t,f,!lift&&flag("cb")?prefs.optString("phone"):"");
        List<String> recipients=lift?Collections.singletonList(pickup.to):new ArrayList<>(contacts);
        Fanout model=new Fanout(a,recipients,t+900);
        flow=null;pickup=null;stopGps();page("Local preview only");
        text(a.kind+" · "+(a.confirmed?"user confirmed":"UNCONFIRMED · no recognised response"));
        try{text(a.encode().length+" private payload bytes before MLS");}catch(Exception e){text("Encoding failed");}
        text(f==null?"Location unavailable or off":describe(f));
        if(!a.callback.isEmpty())text("Callback "+a.callback);
        for(String name:model.snapshot(t).keySet())text(name+" · simulated queue only");
        if(lift)button("Preview recipient’s map action",()->new AlertDialog.Builder(this)
            .setMessage("Open Google Maps? This shares the selected coordinates with an external app or service.")
            .setPositiveButton("Open",(d,i)->{try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(Pickup.map(f))));}
                catch(ActivityNotFoundException e){note("No map viewer installed");}}).setNegativeButton("Cancel",null).show());
        button("Discard test",this::menu);
    }
    private void stopAudio(){
        epoch++;if(tts!=null)tts.stop();
        if(sr!=null){sr.destroy();sr=null;}
    }
    private void prompt(String q){
        int token=epoch;
        if(!speakingReady){hint.setText("Local voice unavailable. Use touch.");return;}
        String key="assist"+token;
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener(){
            public void onStart(String id){}
            public void onError(String id){}
            public void onDone(String id){if(key.equals(id))h.postDelayed(()->listen(token),350);}
        });
        tts.speak(q,TextToSpeech.QUEUE_FLUSH,null,key);
    }
    private void listen(int token){
        if(token!=epoch || !resumed || sr!=null)return;
        final String fallback=pickup==null?"Use touch or Get help now.":"Use touch.";
        try{
            if(Build.VERSION.SDK_INT<31 || !permission(Manifest.permission.RECORD_AUDIO) ||
                !SpeechRecognizer.isOnDeviceRecognitionAvailable(this)){
                hint.setText("No local recognition. "+fallback);return;
            }
            sr=SpeechRecognizer.createOnDeviceSpeechRecognizer(this);
            sr.setRecognitionListener(new RecognitionListener(){
                public void onReadyForSpeech(Bundle b){if(token==epoch)hint.setText("Listening on device…");}
                public void onBeginningOfSpeech(){}
                public void onRmsChanged(float v){}
                public void onBufferReceived(byte[] b){}
                public void onEndOfSpeech(){}
                public void onPartialResults(Bundle b){}
                public void onEvent(int i,Bundle b){}
                public void onError(int error){if(token==epoch){stopAudio();hint.setText("No answer recognised. "+fallback);}}
                public void onResults(Bundle b){
                    if(token!=epoch)return;
                    ArrayList<String> r=b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    stopAudio();answer(r==null||r.isEmpty()?"":r.get(0));
                }
            });
            Intent i=new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE,"en-AU").putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE,true);
            sr.startListening(i);
        }catch(RuntimeException e){stopAudio();hint.setText("Local recognition unavailable. "+fallback);}
    }
    private void startGps(){
        if(loc==null||checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED)return;
        try{loc.requestLocationUpdates(LocationManager.GPS_PROVIDER,2000,0,this);}
        catch(RuntimeException ignored){gps=null;}
    }
    private void stopGps(){gps=null;if(loc!=null)loc.removeUpdates(this);}
    public void onLocationChanged(Location l){
        long age=SystemClock.elapsedRealtimeNanos()-l.getElapsedRealtimeNanos();
        if(age<0||age>120000000000L||!l.hasAccuracy()||l.getAccuracy()<=0||l.getAccuracy()>65535)return;
        try{gps=new Assist.Fix(l.getLatitude(),l.getLongitude(),(int)Math.ceil(l.getAccuracy()),now()-age/1000000000L);}
        catch(IllegalArgumentException ignored){gps=null;}
        updateLocation();
    }
    public void onStatusChanged(String p,int s,Bundle b){}
    public void onProviderEnabled(String p){}
    public void onProviderDisabled(String p){gps=null;updateLocation();}
    private String describe(Assist.Fix f){
        return String.format(Locale.ROOT,"%.6f, %.6f · accuracy ~%d m · %d s old",f.lat,f.lon,f.metres,now()-f.seconds);
    }
    private void updateLocation(){
        if(location==null)return;
        Assist.Fix f=pickup!=null && pickup.fix!=null?pickup.fix:gps;
        location.setText(Pickup.fresh(f,now())?describe(f):"No current location · off or unavailable");
    }
    private void pauseMotion(){motion.enable(false);monitoring=false;if(sensors!=null)sensors.unregisterListener(this);}
    private void monitor(){
        pauseMotion();
        if(!home||!resumed||locked)return;
        if(flag("fall") && sensors!=null && !contacts.isEmpty()){
            Sensor a=sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            monitoring=a!=null && sensors.registerListener(this,a,SensorManager.SENSOR_DELAY_GAME);
            motion.enable(monitoring);
        }
        hint.setText(monitoring?"Possible fall prompts active on this screen only":"Fall check off or unavailable");
    }
    public void onAccuracyChanged(Sensor s,int v){}
    public void onSensorChanged(SensorEvent e){
        if(!home||!monitoring||!resumed)return;
        float[] a=e.values;
        if(motion.sample(e.timestamp/1000000L,Math.sqrt(a[0]*a[0]+a[1]*a[1]+a[2]*a[2]))) {
            h.post(()->{if(home && monitoring && resumed)start(true);});
        }
    }
    private final Runnable pulse=new Runnable(){
        public void run(){
            if(!resumed)return;
            if(flow!=null){
                flow.tick(mono());
                if(!flow.active())finishFlow();
                else clock.setText(flow.timerLabel()+((flow.remaining(mono())+999)/1000)+" s");
            }else if(pickup!=null){
                if(mono()>=pickupEnd){menu();note("Pickup cancelled. No response.");}
                else clock.setText("Pickup closes in "+((pickupEnd-mono()+999)/1000)+" s");
            }
            updateLocation();h.postDelayed(this,500);
        }
    };
    @Override protected void onResume(){super.onResume();resumed=true;monitor();h.post(pulse);}
    @Override protected void onPause(){
        resumed=false;h.removeCallbacks(pulse);pauseMotion();stopGps();stopAudio();
        if(flow!=null||pickup!=null){flow=null;pickup=null;menu();}
        super.onPause();
    }
    @Override protected void onDestroy(){stopAudio();if(tts!=null){tts.shutdown();tts=null;}super.onDestroy();}
}
