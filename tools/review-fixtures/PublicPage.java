package dev.vklab.qa.publicpage;

import android.app.Activity;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import android.webkit.*;

// Standalone AVD-only test fixture. No control IPC, JavaScript, credentials or redirects.
public final class PublicPage extends Activity {
    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        LinearLayout root=new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(12,30,12,28);
        LinearLayout bar=new LinearLayout(this);
        EditText find=new EditText(this);
        find.setHint("Find on public page");
        find.setSingleLine(true);
        find.setShowSoftInputOnFocus(false);
        find.setCursorVisible(false);
        find.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        WebView page=new WebView(this);
        CookieManager.getInstance().setAcceptCookie(false);
        page.getSettings().setAllowFileAccess(false);
        page.getSettings().setAllowContentAccess(false);
        page.getSettings().setTextZoom(145);
        page.setVerticalScrollBarEnabled(false);
        page.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest r){return true;}
        });
        find.setOnEditorActionListener((v,id,event)->{page.findAllAsync(find.getText().toString());return true;});
        bar.addView(find,new LinearLayout.LayoutParams(0,60,1));
        Button secure=new Button(this);
        secure.setText("Secure");
        secure.setOnClickListener(v->getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE));
        bar.addView(secure,new LinearLayout.LayoutParams(135,60));
        root.addView(bar);
        root.addView(page,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(root);
        page.loadUrl("https://www.iana.org/help/example-domains");
    }
}
