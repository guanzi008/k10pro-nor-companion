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
    for(AcarsProvider p:AcarsProvider.values()){
        JSONObject json=api.request(p,"mock-model",text);
        String raw;
        if(p==AcarsProvider.OPENAI){
            check(!json.getBoolean("store"));
            raw=json.getString("input");
        }else raw=json.getJSONArray("messages").getJSONObject(1).getString("content");
        check(raw.equals("ACARS RAW\n"+text));
        check(!json.has("token")&&!json.has("key"));
    }
    check(api.answer(new JSONObject("{output:[{content:[{type:'output_text',text:'消息一'},{type:'output_text',text:'消息二'}]}]}")).equals("消息一\n消息二"));
    check(api.answer(new JSONObject("{choices:[{message:{content:'解析完成'}}]}")).equals("解析完成"));
    for(String x:new String[]{"http://example.com","https://a:b@host/","https://host/a/../v1","https://host/?key=abcd","https://host/#frag"}) {
      boolean failed=false;try{api.base(x);}catch(Exception e){failed=true;}check(failed);
    }
    check(api.base("https://example.test/v1/").equals("https://example.test/v1"));
    AcarsStream s=new AcarsStream();
    byte[] b=Base64.getDecoder().decode(args[0]);
    for(int n=1;n<=b.length;n++){
      s.reset();
      List<AcarsBlock> list=new ArrayList<>();
      for(int i=0;i<b.length;i+=n)list.addAll(s.append(Arrays.copyOfRange(b,i,Math.min(i+n,b.length))));
      check(list.size()==1 && list.get(0).getRaw().equals(text) && list.get(0).getFlight().equals("MU1234") && list.get(0).getRssi()==-87);
    }
    System.out.println("ACARS Android decoder OK, all notification boundaries, 4 request bodies, Responses + Chat Completions, URL validation");
 }
}
