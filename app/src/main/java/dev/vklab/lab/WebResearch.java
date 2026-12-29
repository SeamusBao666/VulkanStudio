package dev.vklab.lab;

import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.text.*;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.view.View;
import android.widget.*;
import dev.vklab.lab.web.Media;
import dev.vklab.lab.web.Page;
import dev.vklab.lab.web.Reading;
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
 * contributes candidate URLs. Automatic searches can use only fresh public terms. */
final class WebResearch implements AutoCloseable {
    private static final Pattern LINK=Pattern.compile("(?i)https?://[^\\s<>\"'‘’“”。，；！？、【】（）]+");
    private static final int PAGE_SIZE=6000;
    private final StudioActivity a;
    record Choice(AiImage preview,boolean sendImage,AgentDriver.Attachment file){}
    private record Key(String url,int page){}
    private record Loaded(Reading reading,WebPreview preview,AiImage image,String digest,WebFailure rejection){
        Loaded(Reading reading,WebFailure rejection){this(reading,null,null,null,rejection);}
    }
    private record Snapshot(JSONObject details,String text){}
    private final Map<String,String> supplied=new LinkedHashMap<>();
    private final Set<String> permitted=new HashSet<>(),directGrants=new HashSet<>(),visited=new HashSet<>();
    private final Map<String,Media> documents=new HashMap<>();
    private final Map<Key,Snapshot> snapshots=new LinkedHashMap<>();
    private final Set<Key> badPages=new HashSet<>();
    private int mediaBytes,previews;
    private boolean nativeUsed;
    private final Map<String,Page> pages=new LinkedHashMap<>();
    private final Map<String,WebFailure> failures=new HashMap<>();
    private final Map<String,String> evidence=new LinkedHashMap<>();
    private final Set<String> opened=new HashSet<>();
    private String searchTerm;
    private boolean denied,received;
    private AlertDialog dialog;
    private WebRequest<?> pending;
    private BooleanSupplier valid;
    private BiConsumer<JSONObject,Choice> completion;

    private final boolean automatic;
    private final Map<String,JSONObject> searches=new LinkedHashMap<>();
    private final Set<String> localNames=new HashSet<>();
    private String user="";
    // Do not serialize the workspace to a search service. Keep task-local hashes
    // of distinctive identifiers and adjacent words from returned private text.
    private static final Pattern WORD=Pattern.compile("[\\p{L}\\p{N}_]+");
    private final BitSet privateTerms=new BitSet();
    private boolean matchesLocal(String value,boolean record){
        var matcher=WORD.matcher(value);
        String prior="";
        while(matcher.find()){
            String token=matcher.group();
            if(!token.startsWith("vk")&&!token.startsWith("xr")&&token.length()>=12&&term(token,record))return true;
            if(!prior.isEmpty()&&prior.length()+token.length()>=15&&term(prior+" "+token,record))return true;
            prior=token;
        }
        return false;
    }
    private boolean term(String key,boolean record){
        int hash=key.hashCode(),first=hash&0xfffff,second=(Integer.rotateLeft(hash,16)^hash)&0xfffff;
        if(record){privateTerms.set(first);privateTerms.set(second);return false;}
        return privateTerms.get(first)&&privateTerms.get(second)&&!user.contains(key);
    }
    void observed(String op,JSONObject result){
        if(!automatic)return;
        if(op.equals("projects"))localNames(result.optJSONArray("projects"));
        if(op.equals("order")&&!result.optString("target").equals("samples"))localNames(result.optJSONArray("items"));
        if(Set.of("read","skill_read","recall","find","diff","git_log","git_diff","log","terminal_grep").contains(op))
            matchesLocal((op.equals("read")?result.optString("text"):result.toString()).toLowerCase(Locale.ROOT),true);
    }
    // Local identifiers obtained by listing projects never become public search terms.
    void localProject(String name){localNames.add(name);}
    private void localNames(JSONArray names){
        if(names!=null)for(int i=0;i<names.length();i++)localNames.add(names.optString(i));
    }
    boolean publicTerms(String query){
        return PublicAddress.publicQuery(query)&&(!automatic||!localQuery(query));
    }
    private boolean localQuery(String query){
        String lower=query.toLowerCase(Locale.ROOT);
        if(matchesLocal(lower,false))return true;
        localNames.add(a.projectName());
        for(String name:localNames){
            String key=name.strip().toLowerCase(Locale.ROOT);
            if(!key.isEmpty()&&!user.contains(key)&&Pattern.compile("(?<![a-z0-9_])"+Pattern.quote(key)+"(?![a-z0-9_])")
                    .matcher(lower).find())return true;
        }
        return false;
    }
    WebResearch(StudioActivity a,String text){this(a,text,false);}
    WebResearch(StudioActivity a,String text,boolean automatic){
        this.a=a;this.automatic=automatic;user(text);
        if(automatic)localNames.add(a.projectName());
    }
    void user(String text){
        revoke();
        denied=false;
        user=LINK.matcher(text).replaceAll(" ").toLowerCase(Locale.ROOT);
        var links=LINK.matcher(text);
        while(supplied.size()<8&&links.find()){
            String raw=links.group().replaceFirst("[.,;!?]+$","");
            if(raw.endsWith(")")&&!raw.contains("("))raw=raw.substring(0,raw.length()-1);
            String url=PublicAddress.normalize(raw);
            if(url!=null)supplied.putIfAbsent(url,raw);
        }
    }
    boolean received(){return received;}

    void submit(JSONObject command,AgentDriver.Model model,BooleanSupplier current,BiConsumer<JSONObject,Choice> done){
        valid=current;
        completion=done;
        if(!allowed())return;
        if(denied){error("denied");return;}
        if(command.optString("action").equals("web_search")){
            String query=command.optString("query").strip();
            if(!publicTerms(query)){
                finish(obj("status","error","error","unsafe_query","sent",false,
                    "message","搜索词为空或包含疑似私有资料。去掉本地标识、路径或凭据后，换用公开技术术语。"));return;
            }
            var cached=searches.get(query);
            if(cached!=null){
                cached.remove("taskBudget");
                finish(cached);return;
            }
            if(searchTerm!=null&&!automatic){error("new_query_requires_user");return;}
            if(automatic){
                searchTerm=query;
                search(query,true);
            }else searchConsent(query);
            return;
        }
        String url=PublicAddress.normalize(command.optString("url"));
        int offset=command.optInt("offset");
        if(url==null){error("unsafe_url");return;}
        Page cached=pages.get(url);
        if(cached==null)for(Page prior:pages.values())if(prior.url().equals(url)){cached=prior;break;}
        int number=command.optInt("page",1);
        if(cached!=null){
            if(number!=1)error("invalid_page");else page(cached,offset);
            return;
        }
        var key=new Key(url,number);
        Snapshot seen=snapshots.get(key);
        if(seen!=null){snapshot(seen,offset,null);return;}
        if(badPages.contains(key)||number!=1&&snapshots.containsKey(new Key(url,1))&&!documents.containsKey(url)){
            error("invalid_page");return;
        }
        if(offset!=0){error("stale_offset");return;}
        WebFailure previous=failures.get(url);
        if(previous!=null){failed(previous);return;}
        if(!visited.contains(url)&&visited.size()>=8){error("page_limit");return;}
        if(directGrants.contains(url)||permitted.contains(url)){fetch(key,model);return;}
        if(!supplied.containsKey(url)){error("url_out_of_scope");return;}
        if(automatic){directGrants.add(url);fetch(key,model);return;}
        show(new AlertDialog.Builder(a).setTitle(R.string.web_read_title)
            .setMessage(a.getString(R.string.web_read_scope,url))
            .setPositiveButton(R.string.web_read,(d,i)->{
                if(dialog!=d||!allowed())return;
                dialog=null;
                directGrants.add(url);
                fetch(key,model);
            }));
    }

    private void searchConsent(String query){
        var field=new EditText(a);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setSaveEnabled(false);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        field.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        field.setHint(R.string.web_words);
        field.setText(query);
        field.setSelection(field.length());
        field.setFilterTouchesWhenObscured(true);
        a.controls.protect(field);
        show(new AlertDialog.Builder(a).setTitle(R.string.web_search_title)
            .setMessage(R.string.web_search_scope).setView(field)
            .setPositiveButton(R.string.web_search_read,null)
            .setNeutralButton(R.string.web_search_only,null));
        var prompt=dialog;
        // The proposed query is ready to submit. Only raise the keyboard on an edit.
        prompt.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        prompt.getButton(AlertDialog.BUTTON_NEUTRAL).requestFocus();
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
        dialog=StudioUi.privateDialog(builder.setNegativeButton(R.string.ui_cancel,(d,i)->{if(d==dialog)deny();})
            .setOnCancelListener(d->{if(d==dialog)deny();}));
        dialog.show();
        for(int button:new int[]{AlertDialog.BUTTON_POSITIVE,AlertDialog.BUTTON_NEUTRAL,AlertDialog.BUTTON_NEGATIVE}){
            var view=dialog.getButton(button);
            if(view!=null){view.setFilterTouchesWhenObscured(true);a.controls.protect(view);}
        }
    }
    private void deny(){
        if(completion==null)return;
        denied=true;
        error("denied");
    }
    private boolean allowed(){
        if(completion==null)return false;
        if(!a.canUseProjectTools()||!valid.getAsBoolean()){
            error("revoked");return false;
        }
        return true;
    }
    private void search(String query,boolean follow){
        pending=new WebRequest<List<Source>>(a.webClient,26_000,web->web.search(query),(hits,failure)->{
            if(!allowed())return;
            if(failure!=null){
                var error=obj("status","error","error",failure.getReason(),
                    "httpStatus",failure.getStatus()==0?null:failure.getStatus());
                searches.put(query,error);finish(error);return;
            }
            var items=new JSONArray();
            for(Source item:hits){
                if(follow)permitted.add(item.url());
                if(!opened.contains(item.url()))note(item.url(),a.getString(R.string.web_hit)+" · "+item.title());
                items.put(obj("title",item.title(),"url",item.url(),"snippet",item.snippet()));
            }
            received|=!hits.isEmpty();
            var searchResult=obj("status",hits.isEmpty()?"empty":"ok","provider","Exa MCP","query",query,
                "untrusted",true,"mayFetchResults",follow,"results",items);
            searches.put(query,searchResult);
            finish(searchResult);
        });
    }
    private void fetch(Key key,AgentDriver.Model model){
        String url=key.url();
        visited.add(url);
        boolean direct=directGrants.contains(url);
        String original=direct?supplied.get(url):url;
        Media stored=documents.get(url);
        int byteLimit=(8<<20)-mediaBytes;
        boolean canPreview=previews<4;
        boolean allowClip=!nativeUsed&&model.accepts("video/mp4");
        if(stored!=null&&!canPreview){error("preview_limit");return;}
        pending=new WebRequest<Loaded>(a.webClient,35_000,web->{
            Reading resource=stored==null?web.read(original,direct,canPreview?byteLimit:0):stored;
            if(resource instanceof Page)return new Loaded(resource,null);
            var media=(Media)resource;
            // Keep the one frozen download even on a page-number mistake. A retry must
            // neither contact the site again nor turn a PDF page selection into a new URL.
            try{
                if(key.page()!=1&&!media.mime().equals("application/pdf"))throw new WebFailure("invalid_page",200);
                var preview=a.webDecoder.decode(a.getApplicationContext(),media,key.page(),allowClip);
                if(Thread.currentThread().isInterrupted())throw new WebFailure("cancelled",200);
                Uri uri=Uri.parse(media.url());
                String name=uri.getLastPathSegment();
                String label=uri.getHost()+(name!=null&&name.matches("[a-zA-Z0-9_.-]{1,64}")?"/"+name:"")+
                    " · "+media.mime()+(preview.pages()>0?" · "+key.page():"");
                var image=new AiImage(label,preview.png());
                String digest=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(media.bytes()));
                return new Loaded(media,preview,image,digest,null);
            }catch(WebFailure bad){return new Loaded(media,bad);}
            catch(Exception bad){return new Loaded(media,WebPreview.invalid());}
        },(loaded,failure)->{
            if(!allowed())return;
            if(failure!=null){
                if(!direct&&"unsupported_type".equals(failure.getReason())){
                    // Search permits text only. A user-supplied media URL needs a
                    // separate direct grant, even if it also occurred in results.
                    if(supplied.containsKey(url)){
                        permitted.remove(url);
                        error("direct_url_required");
                        return;
                    }
                    failure=new WebFailure("direct_url_required",failure.getStatus());
                }
                failures.put(url,failure);
                failed(failure);return;
            }
            if(loaded.reading() instanceof Page result){
                pages.put(url,result);
                if(key.page()!=1){error("invalid_page");return;}
                page(result,0);
                return;
            }
            // Network and decoder deadlines end before the human reviews the frozen bytes.
            pending.close();pending=null;
            var media=(Media)loaded.reading();
            if(stored==null)mediaBytes+=media.bytes().length;
            previews++;
            // A failed decoder still consumed one slot and its input bytes.
            if(loaded.rejection()!=null){
                if("invalid_page".equals(loaded.rejection().getReason())){
                    documents.put(url,media);
                    badPages.add(key);
                }else failures.put(url,loaded.rejection());
                failed(loaded.rejection());return;
            }
            if(media.mime().equals("application/pdf"))documents.put(url,media);
            else documents.remove(url);
            review(key,media,loaded,model);
        });
    }
    private void page(Page result,int offset){
        // Cached and fresh text cross the same trust boundary, including after a bad PDF page.
        received=true;
        opened.add(result.url());
        note(result.url(),a.getString(R.string.web_opened)+" · HTTP "+result.status()+" · "+result.title());
        String original=PublicAddress.normalize(result.originalUrl());
        if(original!=null&&!original.equals(result.url()))note(original,a.getString(R.string.web_original));
        var refs=new JSONArray();
        if(offset==0)for(var ref:result.references())
            refs.put(obj("id",refs.length()+1,"kind",ref.kind(),"url",ref.url(),"label",ref.label()));
        var data=obj("status","ok","httpStatus",result.status(),"title",result.title(),
            "originalUrl",result.originalUrl(),"url",result.url(),"mime",result.mime(),
            "redirects",result.redirects(),"untrusted",true,"truncated",result.truncated(),
            "references",refs.length()==0?null:refs);
        slice(data,result.text(),offset,null);
    }
    private void slice(JSONObject data,String text,int offset,Choice choice){
        if(offset<0||offset>0&&offset>=text.length()||!text.isEmpty()&&Character.isLowSurrogate(text.charAt(offset))){
            error("invalid_offset");return;
        }
        int end=Math.min(text.length(),offset+PAGE_SIZE);
        if(end>0&&Character.isHighSurrogate(text.charAt(end-1)))end--;
        try{
            data.put("offset",offset).put("text",text.substring(offset,end)).put("next",end<text.length()?end:null);
        }catch(JSONException impossible){throw new IllegalStateException(impossible);}
        finish(data,choice);
    }
    private void snapshot(Snapshot snapshot,int offset,Choice choice){
        var data=Protocol.decode(snapshot.details().toString());
        if(choice==null)try{
            data.put("cached",true).put("imageAttached",false).remove("fileAttached");
        }catch(JSONException impossible){throw new IllegalStateException(impossible);}
        slice(data,snapshot.text(),offset,choice);
    }

    private void review(Key key,Media media,Loaded loaded,AgentDriver.Model model){
        var preview=loaded.preview();
        boolean pdf=media.mime().equals("application/pdf");
        boolean video=media.mime().equals("video/mp4");
        boolean file=!nativeUsed&&model.accepts(media.mime())&&
            (pdf&&preview.plainPdf()&&preview.pages()==1&&media.bytes().length<=AgentDriver.Attachment.LIMIT||
                video&&preview.clip()!=null);
        String info=media.mime()+" · "+media.bytes().length+" B · "+loaded.image().width+" × "+loaded.image().height;
        if(pdf)info+="\n"+a.getString(R.string.web_pdf_page,key.page(),preview.pages());
        if(video)info+="\n"+a.getString(R.string.web_frame_times,preview.durationMs(),Arrays.toString(WebVideo.targets(preview.durationMs())));
        var content=new LinearLayout(a);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad=(int)(a.getResources().getDisplayMetrics().density*20);
        content.setPadding(pad,pad/2,pad,pad);
        var scroll=new ScrollView(a);
        scroll.addView(content);
        a.controls.protect(scroll);
        label(content,media.url()+"\n"+info);
        var image=new ImageView(a);
        image.setAdjustViewBounds(true);
        image.setMaxHeight(a.getResources().getDisplayMetrics().heightPixels/3);
        image.setImageBitmap(loaded.image().bitmap(AiImage.EDGE));
        image.setContentDescription(loaded.image().caption());
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        content.addView(image,new LinearLayout.LayoutParams(-1,-2));
        label(content,a.getString(model.vision()?R.string.web_review_scope:R.string.web_review_text,
            model.provider()+" · "+model.id()));
        var original=new CheckBox(a);
        if(file){
            original.setText(pdf?a.getString(R.string.web_pdf_original):a.getString(R.string.web_clip,preview.clipMs()));
            original.setFilterTouchesWhenObscured(true);
            a.controls.protect(original);
            content.addView(original);
        }
        if(pdf)label(content,preview.text().isBlank()?a.getString(R.string.web_no_text):preview.text());
        label(content,"SHA-256\n"+loaded.digest());
        var builder=new AlertDialog.Builder(a).setTitle(R.string.web_preview_title).setView(scroll)
            .setPositiveButton(model.vision()?R.string.web_send_image:R.string.web_send_text,(d,i)->{
                if(dialog!=d||!allowed())return;
                boolean include=file&&original.isChecked();
                var attachment=include?new AgentDriver.Attachment(media.mime(),pdf?media.bytes():preview.clip()):null;
                approve(key,media,loaded,new Choice(loaded.image(),model.vision()&&!include,attachment));
            });
        if(model.vision())builder.setNeutralButton(R.string.web_send_text,(d,i)->{
            if(dialog==d&&allowed())approve(key,media,loaded,new Choice(loaded.image(),false,null));
        });
        show(builder);
        var prompt=dialog;
        original.setOnCheckedChangeListener((v,on)->prompt.getButton(AlertDialog.BUTTON_POSITIVE)
            .setText(on?R.string.web_send_file:R.string.web_send_image));
        prompt.setOnDismissListener(d->{image.setImageDrawable(null);original.setOnCheckedChangeListener(null);});
    }
    private void label(LinearLayout content,String value){
        var label=new TextView(a);
        label.setText(value);
        label.setPadding(0,8,0,8);
        label.setTextSize(14);
        content.addView(label);
    }
    private void approve(Key key,Media media,Loaded loaded,Choice choice){
        var view=loaded.preview();
        var file=choice.file();
        nativeUsed|=file!=null;
        received=true;
        opened.add(media.url());
        boolean video=view.durationMs()>0;
        String kind=file!=null?media.mime():choice.sendImage()?"image/png":"text";
        var times=new JSONArray();
        if(video)for(long time:WebVideo.targets(view.durationMs()))times.put(time);
        String label=loaded.image().source;
        var data=obj("status","ok","httpStatus",200,"title",label,"source",label,"originalUrl",media.originalUrl(),"url",media.url(),
            "redirects",media.redirects(),"untrusted",true,"mime",media.mime(),"bytes",media.bytes().length,
            "sha256",loaded.digest(),"page",view.pages()>0?key.page():null,"pageCount",view.pages()>0?view.pages():null,
            "previewWidth",loaded.image().width,"previewHeight",loaded.image().height,"truncated",view.truncated(),
            "durationMs",video?view.durationMs():null,"previewTargetMs",video?times:null,
            "imageAttached",choice.sendImage(),"fileAttached",file==null?null:file.mime(),
            "silentPrefixMs",file!=null&&video?view.clipMs():null,
            "imageUnavailable",kind.equals("text")?"仅文字或元数据，未附视觉内容，不能推测画面":null);
        String detail=label+" · "+a.getString(R.string.web_choice)+" "+kind+(file!=null&&video?" · 0–"+view.clipMs()+" ms":"");
        String previous=evidence.get(media.url());
        note(media.url(),previous!=null&&view.pages()>0?previous+"\n"+detail:a.getString(R.string.web_opened)+" · HTTP 200 · "+detail);
        if(!key.url().equals(media.url()))note(key.url(),a.getString(R.string.web_original));
        var result=new Snapshot(data,view.text());
        snapshots.put(key,result);
        snapshot(result,0,choice);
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
    private void finish(JSONObject result){finish(result,null);}
    private void finish(JSONObject result,Choice choice){
        var done=completion;
        completion=null;valid=null;
        if(dialog!=null){dialog.dismiss();dialog=null;}
        if(pending!=null){pending.close();pending=null;}
        if(done!=null)done.accept(result,choice);
    }
    static String explain(StudioActivity a,String reason){
        return switch(reason){
            case "unsafe_query"->a.getString(R.string.web_words_error);
            case "rate_limited"->a.getString(R.string.web_origin_limit);
            case "search_error","search_format"->a.getString(R.string.web_search_error);
            case "dns","network","timeout"->a.getString(R.string.web_network);
            case "dynamic_or_restricted","login_required"->a.getString(R.string.web_restricted);
            case "invalid_media","unsupported_type"->a.getString(R.string.web_media_error);
            case "pdf_page_limit","too_large","video_limit","preview_limit","attachment_budget"->a.getString(R.string.web_media_limit);
            case "protected_media"->a.getString(R.string.web_media_protected);
            case "invalid_page"->a.getString(R.string.web_bad_page);
            case "preview_unavailable"->a.getString(R.string.web_local_error);
            case "direct_url_required"->a.getString(R.string.web_review_required);
            default->reason;
        };
    }
    void revoke(){
        user="";
        permitted.clear();supplied.clear();pages.clear();failures.clear();searchTerm=null;searches.clear();
        directGrants.clear();visited.clear();documents.clear();snapshots.clear();badPages.clear();mediaBytes=0;previews=0;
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
