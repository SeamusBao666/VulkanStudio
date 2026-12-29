package dev.vklab.lab;

import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import static dev.vklab.lab.DeviceControlBackend.Changed;

/** Local WebView hit testing. Only visible control metadata leaves the renderer.
 * References are valid for one observed frame. No caller-provided JavaScript or selectors. */
final class BrowserElements {
    private BrowserElements(){}
    record Control(int ref,String role,String name,int x,int y,boolean focused,boolean checked){
        boolean editor(){return role.equals("textbox")||role.equals("searchbox");}
        JSONObject info(){return Protocol.obj("ref",ref,"role",role,"name",name,
            "focused",focused?true:null,"checked",role.equals("checkbox")||role.equals("radio")?checked:null);}
    }
    private static final String LIST="""
        const v=visualViewport,w=v.width,h=v.height,out=[];
        const fields='input,textarea', others='a[href],button,summary,[role=link],[role=button],[role=checkbox],[role=tab],[role=radio],[aria-label][tabindex]';
        const skip=/password|sign[ -]?in|log[ -]?in|verify|secret|token|account|email|card|credit|auth|otp|phone|file|pay|密码|验证码|登录|授权|支付|账号|手机|邮箱|密钥|\\d{7}|@|:\\/\\//i;
        const map=save?(window[stamp]=new WeakMap()):window[stamp];
        if(!map)return [];
        function collect(selector,limit){
          const all=document.querySelectorAll(selector);
          for(let i=0;i<all.length&&i<limit;i++)nodes.add(all[i]);
        }
        const nodes=new Set();collect(fields,120);collect(others,700);
        for(const e of nodes){
          if(out.length>=64)break;
          if(e.disabled||e.hidden||e.closest('[hidden],[inert],[aria-hidden=true],[aria-disabled=true]')||
             e.checkVisibility&&!e.checkVisibility({checkOpacity:true,checkVisibilityCSS:true}))continue;
          const input=e.matches(fields),edit=input&&['text','search','textarea'].includes(e.type);
          if(input&&(!edit&&!['checkbox','radio','button','submit'].includes(e.type)||
             edit&&(e.readOnly||!['','on','off'].includes(e.autocomplete))))continue;
          const b=e.getBoundingClientRect();
          const l=Math.max(b.left-v.offsetLeft,0),r=Math.min(b.right-v.offsetLeft,w),
                t=Math.max(b.top-v.offsetTop,0),d=Math.min(b.bottom-v.offsetTop,h);
          if(r-l<7||d-t<7)continue;
          const x=(l+r)/2,y=(t+d)/2,hit=document.elementFromPoint(x+v.offsetLeft,y+v.offsetTop);
          if(!hit||!e.contains(hit)||hit.closest(fields+','+others)!==e)continue;
          const a=e.getAttribute('aria-label')||'',hint=e.getAttribute('placeholder')||'';
          let name=(a||hint||(input?'':e.innerText)||e.title||e.querySelector('img')?.alt||'')
              .replace(/[\\s\\p{Cc}\\p{Cf}]+/gu,' ').trim().slice(0,56);
          if(skip.test(name)||edit&&skip.test([e.name,e.id,hint,a].join(' ')))continue;
          let role=edit?(e.type==='search'||/search|搜索/i.test([name,e.name,e.id,e.className,e.getAttribute('role')].join(' '))?'searchbox':'textbox')
             :['checkbox','radio'].includes(e.type)?e.type:e.tagName==='A'?'link':e.getAttribute('role')||'button';
          if(!['button','link','searchbox','textbox','checkbox','radio','tab'].includes(role))continue;
          if(!name&&!edit&&role==='link')continue;
          const ref=out.length+1;
          if(save) map.set(e,ref);
          else if(map.get(e)!==ref)break;
          out.push([ref,role,name,Math.round(x*1000/w),Math.round(y*1000/h),document.activeElement===e,
            !!e.checked||e.getAttribute('aria-checked')==='true']);
        }
        return out;
        """;
    static String query(String key,boolean save){
        return "(()=>{const stamp='"+key+"',save="+save+";"+LIST+"})()";
    }
    static List<Control> read(String value)throws Changed{
        if(value==null||value.length()>48000)throw new Changed();
        var controls=new ArrayList<Control>();
        try{
            var list=new JSONArray(value);
            for(int i=0;i<list.length()&&i<64;i++){
                var input=list.getJSONArray(i);
                int x=input.getInt(3),y=input.getInt(4);
                String name=input.getString(2),role=input.getString(1);
                if(x<0||y<0||x>1000||y>1000||input.getInt(0)!=i+1||role.length()>10||name.length()>56||
                    name.matches("(?s).*[\\p{Cc}\\p{Cf}].*"))throw new Changed();
                controls.add(new Control(i+1,role,name,x,y,input.getBoolean(5),input.getBoolean(6)));
            }
        }catch(JSONException invalid){throw new Changed();}
        return controls;
    }
}
