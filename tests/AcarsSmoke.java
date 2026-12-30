// SPDX-License-Identifier: MIT
// Run with tests/acars-emulator.sh after replaying the radio link case.
import org.json.*;
import io.github.f0c.k10bleplus.acars.*;
import java.util.*;
public class AcarsSmoke{
 static void check(boolean value){if(!value)throw new AssertionError();}
 public static void main(String[] args)throws Exception{
    AcarsApi api=AcarsApi.INSTANCE;
    String text="2.B12345\025111\002M01AMU1234POS CAS 270,LAT N 31.413,LON E120.016,ALT 35000,FOB 015839,UTC 235901,PD -125.0,WD -105,WS 075,TAT -36\003";
    AcarsModels catalog=AcarsModels.INSTANCE;
    JSONObject first=new JSONObject("{data:[{id:'demo-x'},{id:'text-embedding-3'},{id:'vision',architecture:{output_modalities:['image']}},{id:'demo-x'}],has_more:true,last_id:'next'}");
    JSONObject second=new JSONObject("{data:[{id:'demo-x'},{id:'vendor/flight',name:'Flight model'}]}");
    List<AcarsModel> options=catalog.collect(cursor->{
        if(cursor==null)return first;
        check(cursor.equals("next"));return second;
    });
    check(options.size()==4 && options.get(1).getName().equals("Flight model"));
    check(options.get(1).getTextCandidate()&&!options.get(2).getTextCandidate());
    JSONObject alternate=new JSONObject("{models:['flight-a',{model:'flight-b'}]}");
    check(catalog.collect(cursor->alternate).size()==2);
    for(JSONObject bad:Arrays.asList(first,new JSONObject("{data:[]}"),new JSONObject("{}"))){
        boolean rejected=false;
        try{catalog.collect(cursor->bad);}catch(Exception e){rejected=true;}
        check(rejected);
    }
    for(AcarsProvider p:AcarsProvider.values()){
        AcarsAnalysis item=new AcarsAnalysis(text, Collections.emptyList(), Collections.emptyList(),true);
        JSONObject json=api.request(p,"mock-model",item,false);
        String raw;
        if(p==AcarsProvider.OPENAI){
            check(!json.getBoolean("store"));
            raw=json.getString("input");
        }else raw=json.getJSONArray("messages").getJSONObject(1).getString("content");
        JSONObject payload=new JSONObject(raw);
        check(payload.getString("ACARS RAW").equals(text));
        check(payload.has("本地译读") && payload.has("单位候选（未确认）"));
        String skill=p==AcarsProvider.OPENAI ? json.getString("instructions")
            :json.getJSONArray("messages").getJSONObject(0).getString("content");
        check(skill.contains("FOB") && skill.contains("ZFW") && skill.contains("ETB"));
        if(p==AcarsProvider.CUSTOM)check(api.request(p,"mock-model",item,true).has("input"));
        check(!json.has("token")&&!json.has("key"));
    }
    check(api.answer(new JSONObject("{output:[{content:[{type:'output_text',text:'消息一'},{type:'output_text',text:'消息二'}]}]}")).equals("消息一\n消息二"));
    check(api.answer(new JSONObject("{choices:[{message:{content:'解析完成'}}]}")).equals("解析完成"));
    for(String x:new String[]{"http://example.com","https://a:b@host/","https://host/a/../v1","https://host/?key=abcd","https://host/#frag"}) {
      boolean failed=false;try{api.base(x);}catch(Exception e){failed=true;}check(failed);
    }
    check(api.base("https://example.test/v1/").equals("https://example.test/v1"));
    // Public response shapes with deterministic timestamps. Never use a
    // geometric altitude, stale point or mismatched registration as evidence.
    FlightParser parser=FlightParser.INSTANCE;
    FlightInput report=new FlightInput(new FlightKey("mock",null),"B-919A","MU5101",new Geo(30.402,115.368),
        1790000000000L,false,null,false,false);
    JSONObject db=new JSONObject("{response:{aircraft:{type:'C919',icao_type:'C919',registration:'B-919A',mode_s:'781EF0'}}}");
    Airframe plane=parser.aircraft(db,"B-919A");
    check(plane!=null && parser.aircraft(db,"B-1234")==null);
    JSONObject flights=new JSONObject("{response:{flightroute:{callsign:'MU5101',callsign_icao:'CES5101',origin:{icao_code:'ZSSS'},destination:{icao_code:'ZBAA'}}}}");
    AirRoute route=parser.route(flights,"MU5101",Collections.singletonMap("ZSSS","上海虹桥"));
    check(route!=null && route.getOrigin().contains("上海虹桥"));
    check(parser.route(flights,"MU5102",Collections.emptyMap())==null);
    JSONObject radar=new JSONObject("{now:1790000001000,ac:[{r:'B-919A',hex:'781ef0',flight:'CES5101 ',seen:1,seen_pos:1,lat:30.402,lon:115.368,alt_baro:22600,gs:435}]}");
    long now=1790000001000L;
    Observation live=parser.live(radar,report,plane,route,now);
    check(live!=null && live.getTime()==now-1000);
    check(FlightRules.INSTANCE.match(report,plane,route,live).getMatched());
    check(!FlightRules.INSTANCE.match(report,plane,route,parser.live(radar,report,plane,route,now+180000)).getMatched());
    radar.getJSONArray("ac").getJSONObject(0).put("r","B-1234");
    check(parser.live(radar,report,plane,route,now)==null);
    JSONObject tr=new JSONObject("{timestamp:1790000000,r:'B-919A',icao:'781ef0',trace:[[0,30.402,115.368,22800,435,270,1,-320],[1,30.402,115.368,22800,435,270,12,-320,{flight:'CES5101'}]]}");
    Observation obs=parser.recent(tr,report,plane,now);
    check(obs!=null && obs.getTime()==now && obs.getBaroFt()==null && obs.getClimbFpm()==null);
    tr.put("icao","abcdef");
    check(parser.recent(tr,report,plane,now)==null);
    AcarsStream s=new AcarsStream();
    byte[] b=Base64.getDecoder().decode(args[0]);
    for(int n=1;n<=b.length;n++){
      s.reset();
      List<AcarsBlock> list=new ArrayList<>();
      for(int i=0;i<b.length;i+=n)list.addAll(s.append(Arrays.copyOfRange(b,i,Math.min(i+n,b.length))));
      check(list.size()==1 && list.get(0).getRaw().equals(text) && list.get(0).getFlight().equals("MU1234") && list.get(0).getRssi()==-87);
    }
    System.out.println("ACARS Android decoder OK, aircraft and radar matching, all notification boundaries, 4 request bodies, Responses + Chat Completions, URL validation");
 }
}
