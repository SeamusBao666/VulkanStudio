package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.text.*;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.view.View;
import android.widget.*;
import dev.vklab.lab.web.Page;
import dev.vklab.lab.web.PublicAddress;
import dev.vklab.lab.web.Source;
import dev.vklab.lab.web.WebFailure;
import org.json.*;
import java.util.*;
import java.util.function.*;
import java.util.regex.Pattern;
import static dev.vklab.lab.Protocol.obj;

/** Main-thread consent, provenance and bounded snapshots for one built-in task.
 * Only actual composer input (never a question, tool result, history or attachment)
 * contributes URLs or pre-filled search words. */
final class WebResearch implements AutoCloseable {
    private static final Pattern LINK=Pattern.compile("(?i)https?://[^\\s<>\"'‘’“”。，；！？、【】（）]+");
    private static final int PAGE_SIZE=6000;
    private final StudioActivity a;
    private final Set<String> supplied=new LinkedHashSet<>(),permitted=new HashSet<>();
    private final Map<String,Page> pages=new LinkedHashMap<>();
    private final Map<String,WebFailure> failures=new HashMap<>();
    private final Map<String,String> evidence=new LinkedHashMap<>();
    private final Set<String> opened=new HashSet<>();
    private String userText,searchTerm;
    private JSONObject searchResult;
    private boolean denied,received;
    private AlertDialog dialog;
    private WebRequest<?> pending;
    private BooleanSupplier valid;
    private Consumer<JSONObject> completion;

    WebResearch(StudioActivity a,String text){this.a=a;user(text);}
    void user(String text){
        revoke();
        denied=false;
        userText=text;
        var links=LINK.matcher(text);
        while(supplied.size()<8&&links.find()){
            String raw=links.group().replaceFirst("[.,;!?]+$","");
            if(raw.endsWith(")")&&!raw.contains("("))raw=raw.substring(0,raw.length()-1);
            String url=PublicAddress.normalize(raw);
            if(url!=null)supplied.add(url);
        }
    }
    boolean received(){return received;}

    void submit(JSONObject command,BooleanSupplier current,Consumer<JSONObject> done){
        valid=current;
        completion=done;
        if(!allowed())return;
        if(denied){error("denied");return;}
        if(command.optString("action").equals("web_search")){
            String query=command.optString("query").strip();
            if(!PublicAddress.publicQuery(query)){error("unsafe_query");return;}
            if(searchTerm!=null){
                if(query.equals(searchTerm)&&searchResult!=null){
                    searchResult.remove("taskBudget");
                    finish(searchResult);
                }
                else error("new_query_requires_user");
                return;
            }
            searchConsent(query);
            return;
        }
        String url=PublicAddress.normalize(command.optString("url"));
        int offset=command.optInt("offset");
        if(url==null){error("unsafe_url");return;}
        Page cached=pages.get(url);
        if(cached==null)for(Page prior:pages.values())if(prior.url().equals(url)){cached=prior;break;}
        if(cached!=null){page(cached,offset);return;}
        if(offset!=0){error("stale_offset");return;}
        WebFailure previous=failures.get(url);
        if(previous!=null){failed(previous);return;}
        if(pages.size()+failures.size()>=8){error("page_limit");return;}
        if(permitted.contains(url)){fetch(url);return;}
        if(!supplied.contains(url)){error("url_out_of_scope");return;}
        show(new AlertDialog.Builder(a).setTitle(R.string.web_read_title)
            .setMessage(a.getString(R.string.web_read_scope,url))
            .setPositiveButton(R.string.web_read,(d,i)->{
                if(dialog!=d||!allowed())return;
                dialog=null;
                permitted.add(url);
                fetch(url);
            }));
    }

    private void searchConsent(String query){
        var field=new EditText(a);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(120)});
        field.setHint(R.string.web_words);
        if(userText.contains(query))field.setText(query);
        field.setFilterTouchesWhenObscured(true);
        a.controls.protect(field);
        show(new AlertDialog.Builder(a).setTitle(R.string.web_search_title)
            .setMessage(R.string.web_search_scope).setView(field)
            .setPositiveButton(R.string.web_search_read,null)
            .setNeutralButton(R.string.web_search_only,null));
        var prompt=dialog;
        for(int button:new int[]{AlertDialog.BUTTON_POSITIVE,AlertDialog.BUTTON_NEUTRAL})
            prompt.getButton(button).setOnClickListener(v->{
                if(prompt!=dialog||!allowed())return;
                String selected=field.getText().toString().strip();
                if(!PublicAddress.publicQuery(selected)){
                    field.setError(a.getString(R.string.web_words_error));return;
                }
                prompt.dismiss();dialog=null;
                searchTerm=selected;
                search(selected,button==AlertDialog.BUTTON_POSITIVE);
            });
    }
    private void show(AlertDialog.Builder builder){
        dialog=builder.setNegativeButton(R.string.ui_cancel,(d,i)->deny())
            .setOnCancelListener(d->deny()).show();
        for(int button:new int[]{AlertDialog.BUTTON_POSITIVE,AlertDialog.BUTTON_NEUTRAL,AlertDialog.BUTTON_NEGATIVE}){
            var view=dialog.getButton(button);
            if(view!=null)view.setFilterTouchesWhenObscured(true);
        }
    }
    private void deny(){
        if(completion==null)return;
        denied=true;
        error("denied");
    }
    private boolean allowed(){
        if(completion==null)return false;
        if(a.controls.clicking()||!a.foreground()||!valid.getAsBoolean()){
            error("revoked");return false;
        }
        return true;
    }
    private void search(String query,boolean follow){
        pending=new WebRequest<List<Source>>(a.webClient,26_000,web->web.search(query),(hits,failure)->{
            if(!allowed())return;
            if(failure!=null){failed(failure);return;}
            var items=new JSONArray();
            for(Source item:hits){
                if(follow)permitted.add(item.url());
                if(!opened.contains(item.url()))note(item.url(),a.getString(R.string.web_hit)+" · "+item.title());
                items.put(obj("title",item.title(),"url",item.url(),"snippet",item.snippet()));
            }
            received|=!hits.isEmpty();
            searchResult=obj("status",hits.isEmpty()?"empty":"ok","provider","Exa MCP","query",query,
                "untrusted",true,"mayFetchResults",follow,"results",items);
            finish(searchResult);
        });
    }
    private void fetch(String url){
        pending=new WebRequest<Page>(a.webClient,20_000,web->web.fetch(url),(result,failure)->{
            if(!allowed())return;
            if(failure!=null){failures.put(url,failure);failed(failure);return;}
            received=true;
            pages.put(url,result);
            opened.add(result.url());
            note(result.url(),a.getString(R.string.web_opened)+" · HTTP "+result.status()+" · "+result.title());
            page(result,0);
        });
    }
    private void page(Page result,int offset){
        String text=result.text();
        if(offset<0||offset>=text.length()||Character.isLowSurrogate(text.charAt(offset))){
            error("invalid_offset");return;
        }
        int end=Math.min(text.length(),offset+PAGE_SIZE);
        if(Character.isHighSurrogate(text.charAt(end-1)))end--;
        finish(obj("status","ok","httpStatus",result.status(),"title",result.title(),
            "url",result.url(),"redirects",result.redirects(),"untrusted",true,"offset",offset,
            "text",text.substring(offset,end),"next",end<text.length()?end:null,"truncated",result.truncated()));
    }
    private void note(String url,String label){
        if(opened.contains(url)&&evidence.size()>=16&&!evidence.containsKey(url))
            evidence.keySet().stream().filter(old->!opened.contains(old)).findFirst().ifPresent(evidence::remove);
        if(evidence.size()<16||evidence.containsKey(url))
            evidence.put(url,label.replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]"," "));
    }
    String receipt(){
        var out=new StringBuilder();
        evidence.forEach((url,title)->out.append('\n').append(title).append("\n↗ ").append(url));
        return out.toString();
    }
    private void failed(WebFailure problem){
        finish(obj("status","error","error",problem.getReason(),
            "httpStatus",problem.getStatus()==0?null:problem.getStatus()));
    }
    private void error(String reason){finish(obj("status","error","error",reason));}
    private void finish(JSONObject result){
        var done=completion;
        completion=null;valid=null;
        if(dialog!=null){dialog.dismiss();dialog=null;}
        if(pending!=null){pending.close();pending=null;}
        if(done!=null)done.accept(result);
    }
    static String explain(StudioActivity a,String reason){
        return switch(reason){
            case "rate_limited"->a.getString(R.string.web_rate_limit);
            case "dns","network","timeout"->a.getString(R.string.web_network);
            case "dynamic_or_restricted","login_required"->a.getString(R.string.web_restricted);
            default->reason;
        };
    }
    void revoke(){
        permitted.clear();supplied.clear();pages.clear();failures.clear();searchTerm=null;searchResult=null;
        if(completion!=null)error("revoked");
    }
    @Override public void close(){completion=null;finish(null);revoke();}

    /** Only local receipts get live links. A URL invented in model text is plain text. */
    static void links(StudioActivity a,TextView label,String receipt){
        var matcher=Pattern.compile("(?m)^↗ (https://\\S+)$").matcher(receipt);
        var display=new SpannableString(receipt);
        boolean found=false;
        while(matcher.find()){
            String url=matcher.group(1);
            if(!url.equals(PublicAddress.normalize(url)))continue;
            found=true;
            display.setSpan(new ClickableSpan(){
                @Override public void onClick(View widget){
                    if(!a.foreground()||a.controls.clicking())return;
                    try{a.startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE));}
                    catch(RuntimeException unavailable){a.hint(a.getString(R.string.ui_no_browser_found));}
                }
            },matcher.start(),matcher.end(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if(found){
            a.controls.protect(label);
            label.setText(display);
            label.setLinkTextColor(StudioUi.MINT);
            label.setMovementMethod(LinkMovementMethod.getInstance());
        }
    }
}
