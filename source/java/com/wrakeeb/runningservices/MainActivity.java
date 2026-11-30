package com.wrakeeb.runningservices;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.text.*;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import java.text.DateFormat;
import java.util.*;
import java.util.concurrent.*;
import rikka.shizuku.Shizuku;
import com.wrakeeb.runningservices.AppActions.Change;

public final class MainActivity extends Activity {
    private static final int BG = 0xff0b0c0e, PANEL = 0xff14161a, RAISED = 0xff1d2025, RULE = 0xff30343b;
    private static final int INK = 0xffeeeef1, MUTED = 0xffaaaeb8, ACCENT = 0xffadc8ff, RED = 0xffffaaa6;
    private static final int REFRESH_INTERVAL = 20_000;
    private static final int RUNNING = 0, INSTALLED = 1, SYSTEM = 2, DISABLED = 3;
    private static final int USER=android.os.Process.myUid() / 100000;
    private static final String AUTO="com.oplus.battery.permission.startup.StartupAppListActivity";
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final List<App> visible=new ArrayList<>();
    private List<App> apps = List.of();
    private List<App> catalog = List.of(); // Owned by the worker.
    private List<String> renderedRows = List.of();
    private final android.util.LruCache<String, Drawable.ConstantState> icons = new android.util.LruCache<>(48);
    private IDeviceShell device;
    private Shizuku.UserServiceArgs args;
    private boolean binding, reading, busy, catalogDirty = true, showRuntime;
    private boolean resumed;
    private String detailRender = "";
    private String lastStopped;
    private Set<String> stoppedPids = Set.of();
    private String restoreSelection;
    private int refreshFill;
    private long updated;
    private int tab;
    private SharedPreferences preferences;
    private AppActions actions;
    private final Set<String> marked = new LinkedHashSet<>();
    private boolean selecting;
    private TextView selectionButton, bulkButton;
    private String query="", issue="", selected, policy="", feedback="";
    private FrameLayout frame;
    private LinearLayout home, details, body;
    private ScrollView detailScroll;
    private TextView refresh, countLabel, count, battery, status, time, empty, listLabel;
    private final TextView[] tabs=new TextView[4];
    private final View[] lines=new View[4];
    private EditText search;
    private ListView list;
    private Rows rows;

    private static final class App {
        final ApplicationInfo info;
        final String name;
        final String search;
        final boolean system;
        final Map<String,String> processes=new LinkedHashMap<>(), services=new LinkedHashMap<>();
        App(ApplicationInfo info, PackageManager pm) {
            this.info=info;
            name=info.loadLabel(pm).toString();
            search=(name + "\n" + info.packageName).toLowerCase(Locale.ROOT);
            system=(info.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP))!=0;
        }
        App(App metadata) {
            info=metadata.info;
            name=metadata.name;
            search=metadata.search;
            system=metadata.system;
        }
        String pkg() { return info.packageName; }
        boolean active() { return !processes.isEmpty() || !services.isEmpty(); }
        boolean editable() { return !system && !DeviceShell.SHIZUKU.equals(pkg()); }
    }

    private final Shizuku.OnBinderReceivedListener ready=this::connect;
    private final Shizuku.OnBinderDeadListener lost=() -> {
        device=null;
        updated=0;
        binding=false;
        policy="";
        draw();
        drawDetail();
    };
    private final Shizuku.OnRequestPermissionResultListener permission=(request,result) -> {
        if (request!=1) return;
        if (result==PackageManager.PERMISSION_GRANTED) connect();
        else { issue="Shizuku access is off."; draw(); }
    };
    private final ServiceConnection service=new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            device=IDeviceShell.Stub.asInterface(binder);
            binding=false;
            issue="";
            read();
            readPolicy();
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            lost.onBinderDead();
        }
    };
    private final Runnable poll=new Runnable() {
        @Override public void run() {
            if (device != null && !busy) read();
            phoneBattery();
            main.postDelayed(this, REFRESH_INTERVAL);
        }
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        preferences = getSharedPreferences("actions", MODE_PRIVATE);
        actions = new AppActions(preferences, getPackageManager(), USER);
        if (saved != null) {
            selecting = saved.getBoolean("selecting");
            ArrayList<String> selection = saved.getStringArrayList("marked");
            if (selection != null) marked.addAll(selection);
            tab = saved.getInt("tab");
            query = saved.getString("query","");
            restoreSelection = saved.getString("selected");
        }
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        args=new Shizuku.UserServiceArgs(new ComponentName(this,DeviceShell.class))
                .daemon(false).processNameSuffix("device").version(4);
        makeHome();
        Shizuku.addBinderDeadListener(lost);
        Shizuku.addRequestPermissionResultListener(permission);
        Shizuku.addBinderReceivedListenerSticky(ready);
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        catalogDirty = true;
        connect();
        phoneBattery();
        read();
        readPolicy();
        main.postDelayed(poll, REFRESH_INTERVAL);
    }

    @Override protected void onPause() {
        resumed = false;
        main.removeCallbacks(poll);
        super.onPause();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("tab",tab);
        state.putString("query",query);
        state.putString("selected",selected);
        state.putBoolean("selecting",selecting);
        state.putStringArrayList("marked",new ArrayList<>(marked));
    }

    @Override protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        Shizuku.removeBinderReceivedListener(ready);
        Shizuku.removeBinderDeadListener(lost);
        Shizuku.removeRequestPermissionResultListener(permission);
        try {
            if (device!=null || binding) Shizuku.unbindUserService(args,service,false);
        } catch (RuntimeException ignored) { }
        worker.shutdownNow();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (busy) return;
        if (selected!=null) back();
        else if (selecting) setSelecting(false);
        else super.onBackPressed();
    }

    private void connect() {
        if (isDestroyed() || binding || device!=null || !Shizuku.pingBinder()) return;
        try {
            if (Shizuku.checkSelfPermission()!=PackageManager.PERMISSION_GRANTED) return;
            binding=true;
            issue="";
            Shizuku.bindUserService(args,service);
            main.postDelayed(() -> {
                if (binding && device==null) {
                    binding=false;
                    issue="Shizuku did not start the process reader. Tap Retry.";
                    draw();
                }
            },9_000);
        } catch (RuntimeException e) {
            binding=false;
            issue="Could not connect to Shizuku.";
        }
        draw();
    }

    private void access() {
        try {
            if (device!=null) {
                catalogDirty = true;
                read();
            }
            else if (!Shizuku.pingBinder()) {
                Intent manager=getPackageManager().getLaunchIntentForPackage(DeviceShell.SHIZUKU);
                if (manager!=null) startActivity(manager);
                else message("Set up Shizuku","Install Shizuku and start it with Wireless debugging.",
                        "Download",() -> open(new Intent(Intent.ACTION_VIEW,Uri.parse("https://shizuku.rikka.app/download/"))));
            } else if (Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED) connect();
            else Shizuku.requestPermission(1);
        } catch (RuntimeException e) {
            issue="Check access in Shizuku’s Authorized applications.";
            draw();
        }
    }

    private void read() {
        if (reading || isDestroyed() || worker.isShutdown()) return;
        reading=true;
        IDeviceShell active=device;
        boolean refreshCatalog = catalogDirty;
        catalogDirty = false;
        draw();
        worker.execute(() -> {
            List<App> result=new ArrayList<>();
            boolean success=false;
            try {
                PackageManager pm=getPackageManager();
                Map<String,App> index=new HashMap<>();
                if (refreshCatalog) {
                    List<App> installed = new ArrayList<>();
                    for (ApplicationInfo info : pm.getInstalledApplications(0)) {
                        if (!info.packageName.equals(getPackageName())) installed.add(new App(info, pm));
                    }
                    installed.sort(Comparator.comparing((App app) -> app.search));
                    catalog = installed;
                }
                for (App item : catalog) {
                    App app = new App(item);
                    result.add(app);
                    index.put(app.pkg(), app);
                }
                if (active!=null) {
                    for (String record:active.snapshot(USER)) {
                        String[] f=record.split("\t",4);
                        if (f.length!=4 || !index.containsKey(f[0])) continue;
                        App app=index.get(f[0]);
                        if ("P".equals(f[1])) app.processes.put(f[2],f[3]);
                        if ("S".equals(f[1])) app.services.put(f[3],f[2]);
                    }
                    success=true;
                }
            } catch (Exception e) {
                android.util.Log.w("RunningServices","Snapshot failed",e);
            }
            final boolean complete=success;
            main.post(() -> {
                if (isDestroyed()) return;
                reading=false;
                if (!result.isEmpty()) apps = result;
                if (refreshCatalog) icons.evictAll();
                if (active!=device || catalogDirty) { read(); return; }
                updated=complete ? System.currentTimeMillis() : 0;
                if (active!=null) issue=complete ? "" : "Could not read Android’s process list. Tap Retry.";
                if (complete && lastStopped != null && lastStopped.equals(selected)) {
                    App app = selection();
                    if (app != null && (app.processes.keySet().stream().anyMatch(pid -> !stoppedPids.contains(pid))
                            || app.services.values().stream().anyMatch(pid -> !stoppedPids.contains(pid)))) {
                        feedback = "App started again";
                        lastStopped = null;
                    }
                }
                draw();
                if (restoreSelection != null) {
                    String pkg = restoreSelection;
                    restoreSelection = null;
                    for (App app : apps) {
                        if (app.pkg().equals(pkg)) {
                            show(app);
                            break;
                        }
                    }
                } else if (!busy) drawDetail();
            });
        });
    }

    private void makeHome() {
        frame=new FrameLayout(this);
        frame.setBackgroundColor(BG);
        home=column();
        home.setPadding(dp(20),0,dp(20),0);
        frame.addView(home,new FrameLayout.LayoutParams(-1,-1));
        setContentView(frame);
        LinearLayout bar=line();
        ImageView mark=new ImageView(this);
        mark.setImageResource(R.drawable.ic_monitor);
        bar.addView(mark,new LinearLayout.LayoutParams(dp(32),dp(32)));
        TextView brand=text("Running Services",20,INK,true);
        brand.setPadding(dp(10),0,0,0);
        bar.addView(brand,weight());
        refresh=button("Connect",INK,true,this::access);
        bar.addView(refresh);
        home.addView(bar,new LinearLayout.LayoutParams(-1,-2));

        LinearLayout panel = column();
        panel.setBackground(shape(PANEL,12,RULE));
        panel.setPadding(dp(16),dp(12),dp(16),dp(8));
        LinearLayout summary=line();
        summary.setGravity(Gravity.TOP);
        LinearLayout left=column(), right=column();
        countLabel=text("Running apps",12,MUTED,true);
        count=text("—",32,INK,true);
        left.addView(countLabel);
        left.addView(count);
        summary.addView(left,weight());
        View split=new View(this);
        split.setBackgroundColor(RULE);
        LinearLayout.LayoutParams splitSpace=new LinearLayout.LayoutParams(dp(1),dp(38));
        splitSpace.gravity=Gravity.CENTER_VERTICAL;
        summary.addView(split,splitSpace);
        right.setPadding(dp(16),0,0,0);
        right.addView(text("Phone battery",12,MUTED,true));
        battery=text("—",32,INK,true);
        right.addView(battery);
        summary.addView(right,weight());
        panel.addView(summary);

        LinearLayout meta=line();
        status=text("",12,MUTED,true);
        time=text("",12,MUTED,false);
        meta.addView(status,weight());
        meta.addView(time);
        panel.addView(meta, margin(4,0));
        home.addView(panel,margin(10,8));
        LinearLayout switcher=line();
        String[] names={"Running","Installed","System","Disabled"};
        for (int i=0;i<names.length;i++) {
            final int choice=i;
            LinearLayout group=column();
            group.setGravity(Gravity.CENTER);
            group.setBackground(ripple(Color.TRANSPARENT,4));
            group.setFocusable(true);
            group.setOnClickListener(v -> {
                if (tab != DISABLED && choice == DISABLED) {
                    hideKeyboard();
                    search.setText("");
                }
                tab = choice;
                draw();
                list.setSelection(0);
            });
            tabs[i]=text(names[i],14,INK,true);
            tabs[i].setGravity(Gravity.CENTER);
            group.addView(tabs[i],new LinearLayout.LayoutParams(-1,0,1));
            lines[i]=new View(this);
            group.addView(lines[i],new LinearLayout.LayoutParams(dp(51),dp(2)));
            switcher.addView(group,new LinearLayout.LayoutParams(0,dp(48),1));
        }
        home.addView(switcher);
        home.addView(divider());

        search=new EditText(this);
        search.setSingleLine();
        search.setTextSize(15);
        search.setTextColor(INK);
        search.setHintTextColor(MUTED);
        search.setHint("Search apps");
        search.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        search.setPadding(dp(12),0,dp(12),0);
        search.setBackground(shape(PANEL,8,RULE));
        search.setText(query);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s,int a,int c,int f) { }
            @Override public void onTextChanged(CharSequence s,int a,int b,int c) { query=s.toString(); filter(); }
            @Override public void afterTextChanged(Editable e) { }
        });
        search.setOnEditorActionListener((v,id,event) -> { hideKeyboard(); return true; });
        LinearLayout.LayoutParams searchSpace=margin(12,5);
        searchSpace.height=dp(48);
        home.addView(search,searchSpace);
        listLabel = text("",12,MUTED,true);
        listLabel.setAccessibilityHeading(true);
        LinearLayout controls = line();
        controls.addView(listLabel,weight());
        selectionButton = button("Select",INK,false,() -> setSelecting(!selecting));
        bulkButton = button("Preset",ACCENT,false,() -> {
            if (selecting) showBulkActions();
            else showPreset();
        });
        controls.addView(selectionButton,new LinearLayout.LayoutParams(-2,-2));
        controls.addView(bulkButton,new LinearLayout.LayoutParams(-2,-2));
        home.addView(controls,margin(0,2));
        empty=text("",14,MUTED,false);
        empty.setPadding(0,dp(18),0,0);
        home.addView(empty);
        list=new ListView(this);
        list.setDivider(new ColorDrawable(RULE));
        list.setDividerHeight(dp(1));
        list.setPadding(0,0,0,dp(8));
        list.setClipToPadding(false);
        list.setSelector(ripple(Color.TRANSPARENT,4));
        rows=new Rows();
        list.setAdapter(rows);
        list.setOnItemClickListener((parent, view, position, id) -> {
            for (App app : apps) {
                if (app.pkg().equals(view.getTag())) {
                    if (busy) return;
                    if (!selecting) show(app);
                    else if (app.editable()) {
                        if (!marked.remove(app.pkg())) marked.add(app.pkg());
                        filter();
                    }
                    return;
                }
            }
        });
        home.addView(list,new LinearLayout.LayoutParams(-1,0,1));
        home.setFocusableInTouchMode(true);
        home.requestFocus();
        draw();
    }

    private void draw() {
        if (isDestroyed()) return;
        boolean online=Shizuku.pingBinder();
        status.setText(updated>0 ? "Live snapshot" : binding ? "Connecting"
                : device!=null ? "Shizuku connected" : online ? "Access required" : "Shizuku offline");
        status.setTextColor(updated>0 ? ACCENT : MUTED);
        time.setText(updated==0 ? "" : "Updated "+DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date(updated)));
        refresh.setText(binding ? "Connecting…" : !issue.isEmpty() ? "Retry"
                : reading && device!=null ? "Refreshing…" : device!=null ? "Refresh" : online ? "Connect" : "Set up");
        refresh.setEnabled(!binding && !(reading && device!=null));
        int fill = device==null ? INK : RAISED;
        if (fill != refreshFill) {
            refreshFill = fill;
            styleButton(refresh, fill, device==null ? BG : INK, device==null ? 0 : RULE);
        }
        countLabel.setText(tab==DISABLED ? "Disabled apps" : tab==SYSTEM ? "Running system apps" : "Running apps");
        int total=0;
        for (App app : apps) {
            if (tab == DISABLED ? !app.info.enabled : app.system == (tab == SYSTEM) && app.active()) total++;
        }
        boolean hasCount = tab == DISABLED ? !apps.isEmpty() : updated > 0;
        count.setText(hasCount ? Integer.toString(total) : "—");
        filter();
    }

    private void filter() {
        for (int i=0;i<tabs.length;i++) {
            tabs[i].setTextColor(i==tab ? INK : MUTED);
            lines[i].setBackgroundColor(i==tab ? ACCENT : Color.TRANSPARENT);
            ((View)tabs[i].getParent()).setSelected(i==tab);
        }
        String needle=query.trim().toLowerCase(Locale.ROOT);
        List<App> matches = new ArrayList<>();
        List<String> presentation = new ArrayList<>();
        for (App app : apps) {
            if (app.search.contains(needle) && inTab(app)) matches.add(app);
        }
        if (tab == DISABLED) matches.sort(Comparator.comparing(app -> app.system));
        for (App app : matches) presentation.add(app.search + "\n" + rowState(app)
                + "\n" + selecting + "\n" + marked.contains(app.pkg()));
        if (!renderedRows.equals(presentation)) {
            visible.clear();
            visible.addAll(matches);
            renderedRows = presentation;
            rows.notifyDataSetChanged();
        }
        selectionButton.setText(selecting ? "Done" : "Select");
        selectionButton.setEnabled(!busy);
        bulkButton.setText(selecting ? "Actions" : "Preset");
        bulkButton.setEnabled(!busy && (!selecting || !marked.isEmpty() || preferences.contains("stop-preset")));
        listLabel.setText(selecting ? marked.size()+" selected" : many(matches.size(),"app","apps"));
        listLabel.setVisibility(selecting || !matches.isEmpty() && (tab==INSTALLED || !needle.isEmpty())
                ? View.VISIBLE : View.INVISIBLE);
        empty.setVisibility(matches.isEmpty() ? View.VISIBLE : View.GONE);
        if (tab == DISABLED) {
            empty.setText(apps.isEmpty() && reading ? "Reading installed apps…"
                    : needle.isEmpty() ? "No disabled apps." : "No disabled apps match your search.");
        } else {
            empty.setText(!issue.isEmpty() ? issue : tab!=INSTALLED && updated==0
                    ? (binding || reading && device!=null ? "Loading running apps…"
                    : "Connect Shizuku to see what’s running.")
                    : !needle.isEmpty() ? "No apps match your search." : "No apps in this view.");
        }
    }

    private boolean inTab(App app) {
        switch (tab) {
            case DISABLED: return !app.info.enabled;
            case INSTALLED: return !app.system;
            case SYSTEM: return updated > 0 && app.info.enabled && app.system && app.active();
            case RUNNING: return updated > 0 && app.info.enabled && !app.system && app.active();
            default: throw new AssertionError(tab);
        }
    }

    private void phoneBattery() {
        Intent data=registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (data==null) return;
        int level=data.getIntExtra(BatteryManager.EXTRA_LEVEL,-1);
        int scale=data.getIntExtra(BatteryManager.EXTRA_SCALE,-1);
        battery.setText(level<0 || scale<=0 ? "—" : Math.round(100f*level/scale)+"%");
        int state=data.getIntExtra(BatteryManager.EXTRA_STATUS,0);
        battery.setContentDescription("Phone battery "+battery.getText()+
                (state==BatteryManager.BATTERY_STATUS_CHARGING ? ", charging" : ""));
    }

    private final class Rows extends BaseAdapter {
        @Override public int getCount() { return visible.size(); }
        @Override public App getItem(int i) { return visible.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public View getView(int i,View old,ViewGroup group) {
            App app=getItem(i);
            AppRow row=old==null ? new AppRow() : (AppRow)old;
            row.setTag(app.pkg());
            row.icon.setImageDrawable(icon(app));
            row.name.setText(app.name);
            row.pkg.setText(app.pkg());
            boolean checked = selecting && marked.contains(app.pkg());
            row.setActivated(checked);
            row.setBackgroundColor(checked ? RAISED : Color.TRANSPARENT);
            row.state.setText(selecting ? (checked ? "Selected" : app.editable() ? "Select" : "Protected") : rowState(app));
            row.state.setTextColor(checked || !app.info.enabled ? ACCENT : MUTED);
            return row;
        }
    }

    private String rowState(App app) {
        if (!app.info.enabled) return "Disabled";
        if (updated==0) return "—";
        if (!app.active()) return "Idle";
        return app.services.isEmpty() ? many(app.processes.size(),"process","processes")
                : many(app.services.size(),"service","services");
    }

    private Drawable icon(App app) {
        Drawable.ConstantState cached = icons.get(app.pkg());
        if (cached != null) return cached.newDrawable(getResources());
        Drawable drawable = app.info.loadIcon(getPackageManager());
        if (drawable.getConstantState() != null) icons.put(app.pkg(), drawable.getConstantState());
        return drawable;
    }

    private final class AppRow extends LinearLayout {
        final ImageView icon;
        final TextView name,pkg,state;
        AppRow() {
            super(MainActivity.this);
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(dp(64));
            setPadding(dp(2),dp(8),dp(2),dp(8));
            icon=new ImageView(MainActivity.this);
            addView(icon,new LinearLayout.LayoutParams(dp(34),dp(34)));
            LinearLayout copy=column();
            copy.setPadding(dp(12),0,dp(8),0);
            name=text("",16,INK,true);
            pkg=text("",12,MUTED,false);
            for (TextView field:new TextView[]{name,pkg}) {
                field.setMaxLines(1);
                field.setEllipsize(TextUtils.TruncateAt.END);
                copy.addView(field);
            }
            addView(copy,weight());
            state=text("",12,MUTED,true);
            addView(state);
            addView(chevron());
        }
    }

    private void show(App app) {
        hideKeyboard();
        selected=app.pkg();
        policy="";
        feedback="";
        detailRender="";
        lastStopped=null;
        stoppedPids=Set.of();
        showRuntime=false;
        details=column();
        details.setBackgroundColor(BG);
        details.setPadding(dp(20),0,dp(20),0);
        LinearLayout bar=line();
        bar.addView(button("‹  Apps",INK,false,this::back));
        details.addView(bar,new LinearLayout.LayoutParams(-1,dp(58)));
        details.addView(divider());
        detailScroll=new ScrollView(this);
        body=column();
        body.setPadding(0,dp(20),0,dp(24));
        detailScroll.addView(body);
        details.addView(detailScroll,new LinearLayout.LayoutParams(-1,0,1));
        frame.addView(details,new FrameLayout.LayoutParams(-1,-1));
        home.setVisibility(View.GONE);
        drawDetail();
        readPolicy();
    }

    private void back() {
        if (busy) return;
        selected=null;
        frame.removeView(details);
        details=null;
        body=null;
        detailScroll=null;
        home.setVisibility(View.VISIBLE);
        read();
    }

    private App selection() {
        for (App app:apps) if (app.pkg().equals(selected)) return app;
        return null;
    }

    private void drawDetail() {
        if (body == null) return;
        App app = selection();
        if (app == null) {
            body.removeAllViews();
            body.addView(text("This app is no longer installed.",15,MUTED,false));
            return;
        }
        boolean enabled = app.info.enabled;
        String activity = !enabled ? "Disabled"
                : updated==0 ? "Activity unavailable" : !app.active() ? "No running process"
                : many(app.processes.size(),"process","processes")+"  ·  "+many(app.services.size(),"service","services");
        String display = app.name+"|"+activity+"|"+policy+"|"+feedback+"|"+busy+"|"+(device!=null)
                +"|"+showRuntime+(showRuntime ? app.processes.toString()+app.services : "");
        if (display.equals(detailRender)) return;
        detailRender = display;
        int previousScroll = detailScroll.getScrollY();
        body.removeAllViews();

        LinearLayout identity = line();
        ImageView appIcon = new ImageView(this);
        appIcon.setImageDrawable(icon(app));
        identity.addView(appIcon,new LinearLayout.LayoutParams(dp(48),dp(48)));
        LinearLayout copy=column();
        copy.setPadding(dp(14),0,0,0);
        TextView title=text(app.name,24,INK,true);
        title.setAccessibilityHeading(true);
        copy.addView(title);
        copy.addView(text(app.pkg(),12,MUTED,false));
        identity.addView(copy,weight());
        body.addView(identity);
        body.addView(text(activity,14,app.active() && enabled && updated>0 ? ACCENT:MUTED,true),margin(14,14));

        LinearLayout actions = line();
        TextView primary;
        if (app.editable()) {
            primary = enabled ? button("Force stop",BG,true,() -> message("Force stop "+app.name+"?",
                    "Android stops all of this app’s processes. Notifications and background work may pause.",
                    "Force stop",() -> change(app,Change.STOP))) : button("Re-enable",BG,true,
                            () -> change(app,Change.ENABLE));
            primary.setEnabled(device != null && !busy);
        } else {
            primary = button("App info",BG,true,() -> open(appInfo(app)));
        }
        styleButton(primary,INK,BG,0);
        actions.addView(primary,weight());
        TextView more = button("More",INK,true,null);
        more.setOnClickListener(view -> showActions(app, view, enabled));
        more.setEnabled(!busy);
        LinearLayout.LayoutParams moreSpace=new LinearLayout.LayoutParams(-2,-2);
        moreSpace.leftMargin=dp(10);
        actions.addView(more,moreSpace);
        body.addView(actions);
        if (!feedback.isEmpty()) {
            TextView message=text(feedback,14,ACCENT,true);
            message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            body.addView(message,margin(12,0));
        }

        heading("App settings");
        if (app.editable() && enabled) {
            boolean restricted=AppActions.isRestricted(policy);
            boolean allowed="allow".equals(policy) || "default".equals(policy);
            setting("Background activity",restricted ? "Restricted" : allowed ? "Allowed" : "Unavailable",
                    !busy && device!=null && (restricted || allowed) ? () -> message(
                            restricted ? "Allow background activity?" : "Restrict background activity?",
                            restricted ? "Remove Android’s background restriction for this app."
                                    : "Android may delay background work and notifications.",
                            restricted ? "Allow" : "Restrict",() -> change(app,restricted ? Change.ALLOW : Change.RESTRICT)) : null);
        }
        setting("Battery usage",null,() -> open(appInfo(app)));
        if (app.editable() && enabled) setting("Auto launch",null,() -> autoLaunch(app));
        if (updated > 0 && app.active()) {
            heading("Activity");
            setting(showRuntime ? "Hide processes & services" : "Processes & services",null,() -> {
                showRuntime = !showRuntime;
                drawDetail();
            });
            if (showRuntime) {
                app.services.forEach((name,pid) -> setting(name.startsWith(".") ? name.substring(1) : name,"Service · PID "+pid,null));
                app.processes.forEach((pid,name) -> setting(name,"Process · PID "+pid,null));
            }
        }
        if (previousScroll > 0) detailScroll.post(() -> {
            if (detailScroll != null) detailScroll.scrollTo(0, previousScroll);
        });
    }

    private void showActions(App app, View anchor, boolean enabled) {
        PopupMenu menu = new PopupMenu(this, anchor);
        Intent launch = enabled ? getPackageManager().getLaunchIntentForPackage(app.pkg()) : null;
        if (launch != null) menu.getMenu().add("Open app").setOnMenuItemClickListener(item -> {
            open(launch);
            return true;
        });
        menu.getMenu().add("App info").setOnMenuItemClickListener(item -> {
            open(appInfo(app));
            return true;
        });
        Intent listener = new Intent("android.service.notification.NotificationListenerService").setPackage(app.pkg());
        if (!getPackageManager().queryIntentServices(listener,0).isEmpty()) {
            menu.getMenu().add("Notification access").setOnMenuItemClickListener(item -> {
                open(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
                return true;
            });
        }
        if (app.editable()) {
            if (enabled) menu.getMenu().add("Limit auto-start").setEnabled(device != null).setOnMenuItemClickListener(item -> {
                message("Limit auto-start for "+app.name+"?",
                        "Stops the app now and restricts background work. You can still open it normally. "
                                + "Notifications may be delayed, and Android or other apps can still open it.",
                        "Limit", () -> change(app,Change.LIMIT_STARTUP));
                return true;
            });
            if (enabled) menu.getMenu().add("Disable app").setEnabled(device != null).setOnMenuItemClickListener(item -> {
                message("Disable "+app.name+"?", "Android prevents the app from opening or running. You can re-enable it from the Disabled tab.",
                        "Disable", () -> change(app,Change.DISABLE));
                return true;
            });
            menu.getMenu().add(Change.RESTORE.label).setEnabled(device != null).setOnMenuItemClickListener(item -> {
                message("Restore previous settings?",
                        "Restores the saved background and enabled settings recorded before this app changed them.",
                        "Restore", () -> change(app,Change.RESTORE));
                return true;
            });
            menu.getMenu().add("Uninstall").setOnMenuItemClickListener(item -> {
                open(new Intent(Intent.ACTION_DELETE, Uri.fromParts("package", app.pkg(), null)));
                return true;
            });
        }
        menu.show();
    }

    private void readPolicy() {
        App app=selection();
        IDeviceShell active=device;
        if (app==null || !app.editable() || active==null || busy || worker.isShutdown()) return;
        worker.execute(() -> {
            String result;
            try { result=active.backgroundPolicy(USER,app.pkg()); }
            catch (Exception e) { result="unknown"; }
            final String state=result;
            main.post(() -> {
                if (!isDestroyed() && active==device && app.pkg().equals(selected) && !busy) {
                    policy=state;
                    drawDetail();
                }
            });
        });
    }

    private void change(App app, Change action) {
        IDeviceShell active=device;
        if (active==null || busy || !app.pkg().equals(selected)) return;
        busy=true;
        if (action == Change.STOP || action == Change.LIMIT_STARTUP) {
            stoppedPids = new HashSet<>(app.processes.keySet());
            stoppedPids.addAll(app.services.values());
        }
        feedback=action == Change.STOP ? "Stopping…" : "Applying…";
        drawDetail();
        worker.execute(() -> {
            AppActions.Result result = apply(active, app, action);
            main.post(() -> {
                if (isDestroyed()) return;
                busy=false;
                feedback=result.message;
                lastStopped=result.stopIssued ? app.pkg() : null;
                catalogDirty=true;
                drawDetail();
                read();
                readPolicy();
                if (result.stopIssued) main.postDelayed(() -> {
                    if (resumed && !busy && app.pkg().equals(lastStopped)) read();
                }, 3_000);
            });
        });
    }

    private AppActions.Result apply(IDeviceShell active, App app, Change action) {
        try {
            return actions.apply(active, app.pkg(), action);
        } catch (SecurityException e) {
            String error = action == Change.DISABLE ? "Android protects this app from being disabled" : "Android blocked this action";
            return new AppActions.Result(false, false, error);
        } catch (Exception e) {
            android.util.Log.w("RunningServices","Action failed",e);
            return new AppActions.Result(false, false, "Android couldn’t complete the action");
        }
    }

    private void setSelecting(boolean enabled) {
        if (busy) return;
        selecting=enabled;
        if (!enabled) marked.clear();
        hideKeyboard();
        filter();
    }

    private void showBulkActions() {
        List<App> targets = new ArrayList<>();
        for (App app : apps) if (app.editable() && marked.contains(app.pkg())) targets.add(app);
        List<String> labels = new ArrayList<>();
        List<Runnable> choices = new ArrayList<>();
        if (device != null && !targets.isEmpty()) {
            for (Change action : List.of(Change.STOP,Change.LIMIT_STARTUP,Change.RESTRICT,Change.ALLOW,
                    Change.DISABLE,Change.ENABLE,Change.RESTORE)) {
                List<App> eligible = new ArrayList<>();
                for (App app : targets) {
                    if (action == Change.RESTORE || app.info.enabled == (action != Change.ENABLE)) eligible.add(app);
                }
                if (eligible.isEmpty()) continue;
                labels.add(action.label);
                choices.add(() -> confirmBulk(eligible,action));
            }
        }
        if (!marked.isEmpty()) {
            labels.add("Save as stop preset");
            choices.add(() -> {
                Set<String> members = new HashSet<>(marked);
                Runnable save = () -> {
                    if (!preferences.edit().putStringSet("stop-preset",members).commit()) {
                        message("Preset couldn’t be saved","Try saving the selection again.",null,null);
                        return;
                    }
                    setSelecting(false);
                    Toast.makeText(this,"Stop preset saved",Toast.LENGTH_SHORT).show();
                };
                if (preferences.contains("stop-preset")) message("Replace stop preset?", "Save the selected apps to the preset.",
                        "Replace", save);
                else save.run();
            });
        }
        if (preferences.contains("stop-preset")) {
            labels.add("Clear stop preset");
            choices.add(() -> message("Clear stop preset?", "Removes the saved selection.",
                    "Clear", () -> {
                        if (!preferences.edit().remove("stop-preset").commit()) {
                            message("Preset couldn’t be cleared","Try clearing the preset again.",null,null);
                            return;
                        }
                        setSelecting(false);
                    }));
        }
        if (labels.isEmpty()) return;
        new AlertDialog.Builder(this).setTitle(many(marked.size(),"selected app","selected apps"))
                .setItems(labels.toArray(new String[0]),(dialog,which) -> choices.get(which).run())
                .setNegativeButton("Cancel",null).show();
    }

    private void showPreset() {
        Set<String> members = preferences.getStringSet("stop-preset",Set.of());
        if (members.isEmpty()) {
            message("Stop preset","Select apps and save them here for one-tap access.",
                    "Select apps",() -> {
                        tab=INSTALLED;
                        search.setText("");
                        setSelecting(true);
                        draw();
                    });
            return;
        }
        List<App> targets = new ArrayList<>();
        for (App app : apps) {
            if (app.editable() && app.info.enabled && members.contains(app.pkg())) targets.add(app);
        }
        List<String> names = new ArrayList<>();
        for (App app : targets) names.add(app.name);
        String available = many(targets.size(),"available app","available apps")+" of "+members.size()+" saved";
        AlertDialog preset = new AlertDialog.Builder(this).setTitle("Stop preset")
                .setMessage(available+(names.isEmpty() ? "" : "\n\n"+TextUtils.join("\n",names)))
                .setPositiveButton("Force stop",(d,w) -> {
                    if (device == null) access();
                    else confirmBulk(targets,Change.STOP);
                })
                .setNeutralButton("Edit",(d,w) -> {
                    marked.clear();
                    for (App app : apps) if (app.editable() && members.contains(app.pkg())) marked.add(app.pkg());
                    tab=INSTALLED;
                    search.setText("");
                    setSelecting(true);
                    draw();
                })
                .setNegativeButton("Close",null).show();
        preset.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(!targets.isEmpty());
    }

    private void confirmBulk(List<App> targets, Change action) {
        if (device == null || busy) return;
        String detail = action == Change.DISABLE ? "These apps will stay disabled until re-enabled."
                : action == Change.RESTORE ? "Restores the original saved settings for the selected apps."
                : action == Change.LIMIT_STARTUP ? "Stops the apps once and restricts future background work."
                : "Apply this action to the selected apps.";
        message(action.label+" · "+many(targets.size(),"app","apps"),detail,"Apply",() -> runBulk(targets,action));
    }

    private void runBulk(List<App> targets, Change action) {
        IDeviceShell active = device;
        if (active == null || busy) return;
        busy = true;
        filter();
        worker.execute(() -> {
            List<String> failures = new ArrayList<>();
            for (App app : targets) {
                if (Thread.currentThread().isInterrupted()) break;
                AppActions.Result result = apply(active, app, action);
                if (!result.success) failures.add(app.name+" — "+result.message);
            }
            main.post(() -> {
                if (isDestroyed()) return;
                busy = false;
                setSelecting(false);
                catalogDirty = true;
                read();
                String summary = (targets.size() - failures.size())+" of "+targets.size()+" completed.";
                if (!failures.isEmpty()) summary += "\n\n"+TextUtils.join("\n",failures);
                message(action.label,summary,null,null);
            });
        });
    }

    private Intent appInfo(App app) {
        return new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+app.pkg()));
    }

    private void autoLaunch(App app) {
        try {
            startActivity(new Intent(AUTO).setPackage("com.oplus.battery"));
        } catch (ActivityNotFoundException | SecurityException e) {
            new AlertDialog.Builder(this).setTitle("Auto launch")
                    .setMessage("Look for Auto launch under Settings → Apps, or under Battery usage in this app’s App info. Availability depends on your OxygenOS build and the app.")
                    .setNegativeButton("Close",null)
                    .setNeutralButton("App info",(d,w) -> open(appInfo(app)))
                    .setPositiveButton("Settings",(d,w) -> open(new Intent(Settings.ACTION_SETTINGS)))
                    .show();
        }
    }

    private void open(Intent intent) {
        try { startActivity(intent); }
        catch (ActivityNotFoundException | SecurityException e) {
            message("Settings unavailable","Android could not open this screen.",null,null);
        }
    }

    private void message(String title,String copy,String action,Runnable accept) {
        AlertDialog.Builder dialog=new AlertDialog.Builder(this).setTitle(title).setMessage(copy)
                .setNegativeButton(action==null ? "Close" : "Cancel",null);
        if (action!=null) dialog.setPositiveButton(action,(d,w) -> accept.run());
        dialog.show();
    }

    private void hideKeyboard() {
        View focus=getCurrentFocus();
        if (focus==null) return;
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(focus.getWindowToken(),0);
        focus.clearFocus();
    }

    private void heading(String title) {
        TextView label=text(title,15,INK,true);
        label.setAccessibilityHeading(true);
        body.addView(label,margin(20,9));
        body.addView(divider());
    }

    private void setting(String title,String subtitle,Runnable action) {
        LinearLayout row=line();
        row.setMinimumHeight(dp(52));
        row.setPadding(0,dp(8),0,dp(8));
        LinearLayout copy=column();
        copy.addView(text(title,15,INK,true));
        if (subtitle != null) copy.addView(text(subtitle,12,MUTED,false));
        row.addView(copy,weight());
        if (action!=null) {
            row.setBackground(ripple(Color.TRANSPARENT,4));
            row.setFocusable(true);
            row.setOnClickListener(v -> action.run());
            row.addView(chevron());
        }
        body.addView(row);
        body.addView(divider());
    }

    private TextView chevron() {
        TextView arrow=text("›",21,MUTED,false);
        arrow.setPadding(dp(9),0,dp(3),0);
        arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return arrow;
    }

    private TextView text(String value,int size,int color,boolean medium) {
        TextView t=new TextView(this);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setTypeface(Typeface.create(medium ? "sans-serif-medium" : "sans-serif",Typeface.NORMAL));
        return t;
    }

    private TextView button(String value,int color,boolean fill,Runnable click) {
        Button b=new Button(this);
        b.setAllCaps(false);
        b.setText(value);
        b.setTextSize(14);
        b.setGravity(Gravity.CENTER);
        b.setMinimumHeight(dp(48));
        b.setMinHeight(dp(48));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setStateListAnimator(null);
        b.setPadding(dp(11),dp(7),dp(11),dp(7));
        styleButton(b,fill ? RAISED : Color.TRANSPARENT,color,fill ? RULE : 0);
        if (click != null) b.setOnClickListener(v -> click.run());
        return b;
    }

    private void styleButton(TextView button,int fill,int ink,int stroke) {
        int disabledInk = fill == INK ? 0xff535866 : MUTED;
        button.setTextColor(new ColorStateList(new int[][]{{-android.R.attr.state_enabled},{}},new int[]{disabledInk,ink}));
        ColorStateList pressed = ColorStateList.valueOf(fill == INK ? 0x26000000 : 0x35ffffff);
        button.setBackground(new RippleDrawable(pressed,shape(fill,8,stroke),shape(Color.WHITE,8,0)));
    }

    private GradientDrawable shape(int fill,int radius,int stroke) {
        GradientDrawable d=new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radius));
        if (stroke!=0) d.setStroke(dp(1),stroke);
        return d;
    }
    private RippleDrawable ripple(int fill,int radius) {
        return new RippleDrawable(ColorStateList.valueOf(0x30ffffff),shape(fill,radius,0),shape(Color.WHITE,radius,0));
    }
    private View divider() {
        View v=new View(this);
        v.setBackgroundColor(RULE);
        v.setLayoutParams(new LinearLayout.LayoutParams(-1,dp(1)));
        return v;
    }
    private LinearLayout column() {
        LinearLayout layout=new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }
    private LinearLayout line() {
        LinearLayout layout=new LinearLayout(this);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }
    private LinearLayout.LayoutParams margin(int top,int bottom) {
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);
        params.setMargins(0,dp(top),0,dp(bottom));
        return params;
    }
    private static LinearLayout.LayoutParams weight() { return new LinearLayout.LayoutParams(0,-2,1); }
    private int dp(int size) { return Math.round(size*getResources().getDisplayMetrics().density); }
    private static String many(int n,String one,String many) { return n+" "+(n==1 ? one : many); }
}
