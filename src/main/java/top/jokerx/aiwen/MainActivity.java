package top.jokerx.aiwen;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.text.*;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import java.io.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import top.jokerx.aiwen.Classroom.Lesson;

public class MainActivity extends Activity {
    private static final int INK = 0xff142e40, MUTED = 0xff586e7d, TEAL = 0xff00766b,
        MINT = 0xffddf5ee, BG = 0xfff3f6f8, WHITE = Color.WHITE, ERROR = 0xffac4225;
    private static final int FILL = -1, WRAP = -2;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService background = Executors.newFixedThreadPool(4);
    private final UpdateProvider.Updates updates = new UpdateProvider.Updates(this,background);
    // 按字节（KB）限制封面缓存，避免高分辨率图片触发 OOM 同时尽量多缓存缩略图
    private final android.util.LruCache<String, Bitmap> covers = new android.util.LruCache<String, Bitmap>(
        Math.min(8192, Math.max(2048, (int)(Runtime.getRuntime().maxMemory() / 1024 / 8)))) {
        @Override protected int sizeOf(String key, Bitmap value) {
            return Math.max(1, value.getByteCount() / 1024);
        }
    };
    private final Set<String> fetching = new HashSet<>(), unavailable = new HashSet<>();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Runnable filterDebounce = this::filter;
    private float density = 1f;
    private ListView listView;
    private Lesson editing;
    private ImageView editImage;
    private byte[] replacement;
    private boolean byType;
    private boolean[] boardTypes = {true,true,true};
    private final List<Lesson> all = new ArrayList<>(), shown = new ArrayList<>();
    private final Set<Lesson> picked = new LinkedHashSet<>();
    private Classroom api;
    private LoginVault vault;
    private LoginVault.Login currentLogin;
    private LocalDate from = LocalDate.now().minusDays(29), to = LocalDate.now();
    private EditText query;
    private final Map<Lesson,CourseFilter> courses = new HashMap<>();
    private final String[] dimensions = {"学期","班级","课次"}, selected = {"","",""};
    private final TextView[] selectors = new TextView[3];
    private final boolean[] selectorActive = new boolean[3];
    private TextView total, select, send, export, hint, range;
    private BaseAdapter adapter;
    private boolean busy;
    private Dialog progress;
    private TextView stage;
    private volatile boolean stop;
    private final DateTimeFormatter date = DateTimeFormatter.ofPattern("yy.MM.dd");

    private static final class LessonHolder {
        final LinearLayout row;
        final GradientDrawable rowBg, tagBg, markBg;
        final FrameLayout cover;
        final ImageView thumb, pen;
        final TextView title, sub, time, tag, mark;
        Lesson bound;
        String lessonId = "";
        boolean lastChecked;
        LessonHolder(LinearLayout row, GradientDrawable rowBg, FrameLayout cover,
                     ImageView thumb, ImageView pen, TextView title, TextView sub,
                     TextView time, TextView tag, GradientDrawable tagBg,
                     TextView mark, GradientDrawable markBg) {
            this.row = row;
            this.rowBg = rowBg;
            this.cover = cover;
            this.thumb = thumb;
            this.pen = pen;
            this.title = title;
            this.sub = sub;
            this.time = time;
            this.tag = tag;
            this.tagBg = tagBg;
            this.mark = mark;
            this.markBg = markBg;
        }
    }

    private int dp(int n) { return Math.round(n * density); }
    private GradientDrawable bg(int color, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radius));
        return g;
    }
    private LinearLayout box(boolean vertical, int padding) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setPadding(dp(padding),dp(padding),dp(padding),dp(padding));
        return l;
    }
    private <T extends View> T add(LinearLayout parent, T v, int width, int height, int gap) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(width, height);
        if (width == 0 || height == 0) p.weight = 1;
        if (parent.getOrientation() == LinearLayout.VERTICAL) p.topMargin = dp(gap);
        else p.leftMargin = dp(gap);
        parent.addView(v,p);
        return v;
    }
    private TextView text(String s, int size, int color, boolean bold) {
        TextView v = new TextView(this);
        v.setText(s);
        v.setTextColor(color);
        v.setTextSize(size);
        if (bold) v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setGravity(Gravity.CENTER_VERTICAL);
        return v;
    }
    private TextView action(String s, int color, int fill, Runnable click) {
        TextView b = text(s,15,color,true);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(44));
        b.setPadding(dp(10),dp(6),dp(10),dp(6));
        b.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(fill==TEAL ? 0x30ffffff : 0x1800766b),bg(fill,13),null));
        b.setOnClickListener(v -> { if (!busy) click.run(); });
        b.setFocusable(true);
        return b;
    }
    private void icon(TextView v,int id,int size,int color,boolean right) {
        android.graphics.drawable.Drawable d=getDrawable(id).mutate();
        d.setTint(color);
        d.setBounds(0,0,dp(size),dp(size));
        v.setCompoundDrawablesRelative(right ? null : d,null,right ? d : null,null);
        v.setCompoundDrawablePadding(dp(right ? 2 : 7));
    }
    private ImageView tool(int id,String description,Runnable run) {
        ImageView v=new ImageView(this);
        v.setImageResource(id);
        v.setContentDescription(description);
        v.setPadding(dp(11),dp(11),dp(11),dp(11));
        v.setBackgroundResource(android.R.drawable.list_selector_background);
        v.setFocusable(true);
        v.setOnClickListener(view -> { if (!busy) run.run(); });
        return v;
    }
    private EditText field(String placeholder) {
        EditText e = new EditText(this);
        e.setSingleLine();
        e.setHint(placeholder);
        e.setHintTextColor(0xff71848a);
        e.setTextColor(INK);
        e.setTextSize(16);
        e.setBackground(bg(BG,12));
        e.setPadding(dp(14),dp(10),dp(14),dp(10));
        e.setMinHeight(dp(48));
        return e;
    }
    private ImageView logo() {
        ImageView v = new ImageView(this);
        v.setImageResource(R.drawable.mark);
        return v;
    }
    private boolean narrow() {
        return getResources().getConfiguration().screenWidthDp < 360;
    }
    private void hideKeyboard() {
        View v = getCurrentFocus();
        if (v != null) {
            getSystemService(InputMethodManager.class).hideSoftInputFromWindow(v.getWindowToken(),0);
            v.clearFocus();
        }
    }
    private void toast(String msg) { Toast.makeText(this,msg,Toast.LENGTH_LONG).show(); }
    private void ui(Runnable task) {
        runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) task.run(); });
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        density = getResources().getDisplayMetrics().density;
        vault = new LoginVault(this);
        loginScreen(true);
        updates.check(false);
    }
    @Override protected void onResume() {
        super.onResume();
        updates.resume();
    }
    @Override protected void onDestroy() {
        stop = true;
        mainHandler.removeCallbacks(filterDebounce);
        worker.shutdownNow();
        background.shutdownNow();
        if (progress != null) progress.dismiss();
        super.onDestroy();
    }

    private final class LoginOptions {
        final CheckBox remember = new CheckBox(MainActivity.this);
        final CheckBox automatic = new CheckBox(MainActivity.this);
        LoginOptions(LinearLayout parent) {
            LinearLayout line = add(parent,box(false,0),FILL,WRAP,8);
            add(line,remember,0,WRAP,0);
            add(line,automatic,0,WRAP,0);
            for (CheckBox choice:new CheckBox[]{remember,automatic}) {
                choice.setMinHeight(dp(44));
                choice.setTextSize(13);
                choice.setTextColor(INK);
            }
            remember.setText("记住密码");
            automatic.setText("自动恢复登录");
            remember.setChecked(vault.remembered());
            automatic.setChecked(vault.automatic());
            automatic.setOnCheckedChangeListener((v,on) -> { if (on) remember.setChecked(true); });
            remember.setOnCheckedChangeListener((v,on) -> { if (!on) automatic.setChecked(false); });
        }
        void save() {
            if (!vault.save(currentLogin,remember.isChecked(),automatic.isChecked()))
                toast("本机加密保存失败，请下次手动登录");
        }
    }

    private void loginSettings() {
        LinearLayout panel=box(true,20);
        LoginOptions options=new LoginOptions(panel);
        add(panel,text("自动恢复只使用本机已有的登录状态。失效后需手动登录，不会在后台重新登录。",13,MUTED,false),FILL,WRAP,8);
        new AlertDialog.Builder(this).setTitle("登录设置").setView(panel)
            .setNegativeButton("取消",null).setPositiveButton("保存",(d,w) -> options.save()).show();
    }

    private void logout() {
        new AlertDialog.Builder(this).setTitle("退出登录？")
            .setMessage("将清除本机保存的账号、密码和登录状态。")
            .setNegativeButton("取消",null).setPositiveButton("退出登录",(d,w) -> {
                vault.clear();
                loginScreen();
            }).show();
    }

    private void loginScreen() {
        if (currentLogin != null && vault.automatic()) vault.save(currentLogin,true,false);
        else vault.pause();
        loginScreen(false);
    }

    private void loginScreen(boolean launch) {
        api = null;
        currentLogin = null;
        courses.clear();
        Arrays.fill(selected,"");
        covers.evictAll();
        fetching.clear();
        unavailable.clear();
        all.clear();
        shown.clear();
        picked.clear();
        mainHandler.removeCallbacks(filterDebounce);
        listView = null;
        adapter = null;
        total = select = range = export = send = hint = null;
        query = null;
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout outer = box(true,18);
        outer.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            new int[]{WHITE,0xffe5f7f2,BG}));
        scroll.addView(outer);
        outer.setGravity(Gravity.CENTER);
        LinearLayout panel = add(outer,box(true,0),Math.min(dp(432),getResources().getDisplayMetrics().widthPixels-dp(36)),WRAP,0);
        LinearLayout banner=add(panel,box(false,0),FILL,WRAP,0);
        banner.setPadding(dp(16),0,0,0);
        banner.setBackground(bg(0xffdcf4ee,22));
        banner.setClipToOutline(true);
        LinearLayout brand=add(banner,box(true,0),0,WRAP,0);
        add(brand,text("爱问云助手",24,INK,true),FILL,WRAP,0);
        add(brand,text("板书导出  ·  课堂上传",13,TEAL,false),FILL,WRAP,5);
        ImageView art=add(banner,new ImageView(this),dp(narrow()?105:144),dp(narrow()?86:112),0);
        art.setImageResource(R.drawable.geometry);
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        LinearLayout card = add(panel,box(true,18),FILL,WRAP,14);
        card.setBackground(bg(WHITE,22));
        add(card,text("教师登录",20,INK,true),FILL,WRAP,0);
        EditText name = add(card,field("爱问云账号"),FILL,WRAP,20);
        icon(name,R.drawable.ic_user,19,MUTED,false);
        name.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        name.setSaveEnabled(false);
        name.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        name.setImeOptions(EditorInfo.IME_ACTION_NEXT);
        EditText password = add(card,field("密码"),FILL,WRAP,12);
        icon(password,R.drawable.ic_lock,19,MUTED,false);
        password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        password.setSaveEnabled(false);
        password.setImeOptions(EditorInfo.IME_ACTION_DONE);
        LoginVault.Login saved=vault.load();
        LoginOptions options=new LoginOptions(card);
        if (saved!=null) {
            name.setText(saved.name);
            password.setHint("已记住密码，可直接登录");
            name.addTextChangedListener(new TextWatcher() {
                public void beforeTextChanged(CharSequence s,int a,int b,int c) {}
                public void onTextChanged(CharSequence s,int a,int b,int c) {}
                public void afterTextChanged(Editable s) {
                    password.setHint(vault.remembered() && saved.name.equals(s.toString().trim())
                        ? "已记住密码，可直接登录" : "密码");
                }
            });
        }
        options.remember.setOnClickListener(v -> {
            if (!options.remember.isChecked()) {
                vault.clear();
                password.setHint("密码");
            }
        });
        options.automatic.setOnClickListener(v -> { if (!options.automatic.isChecked()) vault.pause(); });
        TextView error = add(card,text("",14,ERROR,false),FILL,WRAP,10);
        error.setVisibility(View.GONE);
        TextView button = add(card,action("登录",WHITE,TEAL,() -> {
            String account = name.getText().toString().trim(), pass = password.getText().toString();
            boolean reuse = pass.isEmpty() && saved!=null && saved.name.equals(account) && vault.remembered();
            if (account.isEmpty() || (pass.isEmpty() && !reuse)) {
                error.setText("请输入教师账号和密码");
                error.setVisibility(View.VISIBLE);
                return;
            }
            hideKeyboard();
            password.setText("");
            error.setVisibility(View.GONE);
            SharedPreferences prefs = getSharedPreferences("install",MODE_PRIVATE);
            String id = prefs.getString("id","android-" + UUID.randomUUID());
            prefs.edit().putString("id",id).apply();
            start("正在登录爱问云",false);
            worker.execute(() -> {
                Classroom session = new Classroom();
                try {
                    String digest=reuse ? saved.digest : Classroom.passwordDigest(pass);
                    session.login(account,digest,id);
                    ui(() -> {
                        finishTask();
                        currentLogin=new LoginVault.Login(account,digest,session);
                        options.save();
                        api = session;
                        history();
                        refresh();
                    });
                } catch (Exception e) {
                    ui(() -> {
                        finishTask();
                        vault.pause();
                        options.automatic.setChecked(false);
                        if (reuse && e instanceof Classroom.Problem) {
                            vault.clear();
                            options.remember.setChecked(false);
                            password.setHint("请重新输入密码");
                        }
                        error.setText(reason(e));
                        error.setVisibility(View.VISIBLE);
                    });
                }
            });
        }),FILL,dp(52),20);
        password.setOnEditorActionListener((v,action,event) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            button.performClick();
            return true;
        });
        TextView note=add(panel,text("登录状态仅加密保存在本机。手动登录可能使其他设备下线。",13,MUTED,false),FILL,WRAP,18);
        note.setPadding(dp(10),0,dp(10),0);
        note.setLineSpacing(dp(3),1);
        add(panel,action("v"+BuildConfig.VERSION_NAME+"  ·  检查更新",TEAL,BG,() -> updates.check(true)),FILL,WRAP,6);
        outer.setFocusableInTouchMode(true);
        setContentView(scroll);
        outer.requestFocus();
        if (launch && saved!=null && vault.automatic()) {
            if (saved.session == null) {
                error.setText("尚无可恢复的登录状态，请手动登录一次");
                error.setVisibility(View.VISIBLE);
                return;
            }
            currentLogin = saved;
            api = saved.session;
            history();
            refresh();
        }
    }

    private void history() {
        LinearLayout root = box(true,0);
        LinearLayout top = add(root,box(false,0),FILL,WRAP,0);
        top.setBackgroundColor(WHITE);
        top.setPadding(dp(16),dp(12),dp(6),dp(10));
        add(top,logo(),dp(38),dp(38),0);
        LinearLayout header = add(top,box(true,0),0,WRAP,10);
        add(header,text("历史课堂",21,INK,true),FILL,WRAP,0);
        TextView account = add(header,text(api.teacher+" · "+api.org,12,MUTED,false),FILL,WRAP,1);
        account.setSingleLine();
        account.setEllipsize(TextUtils.TruncateAt.END);
        add(top,tool(R.drawable.ic_refresh,"刷新课堂",this::refresh),dp(44),dp(44),4);
        add(top,tool(R.drawable.ic_more,"更多",() -> new AlertDialog.Builder(this)
            .setTitle("爱问云助手 v"+BuildConfig.VERSION_NAME)
            .setItems(new String[]{"登录设置","检查更新","退出登录"},(d,w) -> {
                if (w==0) loginSettings();
                else if (w==1) updates.check(true);
                else logout();
            }).show()),dp(44),dp(44),0);
        LinearLayout filters = add(root,box(true,0),FILL,WRAP,0);
        filters.setPadding(dp(14),dp(3),dp(14),dp(8));
        filters.setBackgroundColor(WHITE);
        LinearLayout tools = add(filters,box(false,0),FILL,WRAP,0);
        range = add(tools,compact("",this::dates),WRAP,dp(40),0);
        range.setSingleLine(false);
        range.setMaxLines(2);
        range.setPadding(dp(10),0,dp(10),0);
        icon(range,R.drawable.ic_calendar,16,TEAL,false);
        query = add(tools,field(narrow()?"班级、老师或课次":"搜索班级、老师或课次"),0,dp(40),8);
        icon(query,R.drawable.ic_search,17,MUTED,false);
        query.setTextSize(13);
        query.setMinHeight(0);
        query.setPadding(dp(9),0,dp(6),0);
        LinearLayout choices = add(filters,box(false,0),FILL,WRAP,5);
        for (int i=0;i<dimensions.length;i++) {
            int level=i;
            selectors[i]=add(choices,compact("",() -> choose(level)),0,dp(38),i==0 ? 0 : 4);
            selectors[i].setPadding(dp(5),0,dp(5),0);
            selectorActive[i]=false;
            selectors[i].setTextColor(INK);
            icon(selectors[i],R.drawable.ic_down,14,MUTED,true);
            selectors[i].setBackground(bg(WHITE,10));
        }
        add(choices,compact("重置",() -> {
            Arrays.fill(selected,"");
            mainHandler.removeCallbacks(filterDebounce);
            query.setText("");
            hideKeyboard();
            filter();
        }),dp(46),dp(38),4).setBackground(bg(WHITE,10));
        query.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        query.setOnEditorActionListener((v,a,event) -> {
            mainHandler.removeCallbacks(filterDebounce);
            filter();
            hideKeyboard();
            return true;
        });
        query.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s,int a,int b,int c) {}
            public void onTextChanged(CharSequence s,int a,int b,int c) {}
            public void afterTextChanged(Editable s) {
                mainHandler.removeCallbacks(filterDebounce);
                if (s == null || s.length() == 0) filter();
                else mainHandler.postDelayed(filterDebounce, 120);
            }
        });
        LinearLayout summary = add(root,box(false,0),FILL,WRAP,0);
        summary.setPadding(dp(18),0,dp(8),0);
        total = add(summary,text("",14,INK,true),0,WRAP,0);
        select = add(summary,action("全选",TEAL,BG,() -> {
            if (picked.size() == shown.size()) picked.clear(); else picked.addAll(shown);
            update();
        }),WRAP,WRAP,0);
        hint = add(root,text("",15,MUTED,false),FILL,WRAP,0);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0,dp(20),0,0);
        ListView list = add(root,new ListView(this),FILL,0,0);
        listView = list;
        list.setPadding(dp(12),0,dp(12),dp(12));
        list.setClipToPadding(false);
        list.setDivider(null);
        list.setDividerHeight(dp(10));
        list.setSelector(android.R.color.transparent);
        final int strokeW = dp(1);
        final boolean isNarrow = narrow();
        adapter = new BaseAdapter() {
            public int getCount() { return shown.size(); }
            public Object getItem(int i) { return shown.get(i); }
            public long getItemId(int i) { return i; }
            public View getView(int i, View convert, ViewGroup parent) {
                LessonHolder h;
                if (convert == null) {
                    LinearLayout row = box(false,12);
                    GradientDrawable rowBg = bg(WHITE,16);
                    rowBg.setStroke(strokeW,0xffe6ebef);
                    row.setBackground(rowBg);
                    FrameLayout cover = add(row,new FrameLayout(MainActivity.this),dp(isNarrow?60:78),dp(65),0);
                    cover.setBackground(bg(BG,10));
                    cover.setClipToOutline(true);
                    ImageView thumb = new ImageView(MainActivity.this);
                    thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    cover.addView(thumb,FILL,FILL);
                    ImageView pen = new ImageView(MainActivity.this);
                    pen.setImageResource(R.drawable.ic_edit);
                    pen.setPadding(dp(4),dp(4),dp(4),dp(4));
                    pen.setBackground(bg(0xfaffffff,7));
                    cover.addView(pen,new FrameLayout.LayoutParams(dp(22),dp(22),Gravity.BOTTOM|Gravity.END));
                    LinearLayout info = add(row,box(true,0),0,WRAP,isNarrow?8:12);
                    TextView title = add(info,text("",isNarrow?15:16,INK,true),FILL,WRAP,0);
                    title.setBreakStrategy(Layout.BREAK_STRATEGY_BALANCED);
                    title.setMaxLines(2);
                    title.setEllipsize(TextUtils.TruncateAt.END);
                    TextView sub = add(info,text("",12,MUTED,false),FILL,WRAP,3);
                    sub.setSingleLine();
                    sub.setEllipsize(TextUtils.TruncateAt.END);
                    LinearLayout line = add(info,box(false,0),FILL,WRAP,8);
                    TextView time = add(line,text("",12,MUTED,false),0,WRAP,0);
                    time.setSingleLine();
                    time.setAutoSizeTextTypeUniformWithConfiguration(10,12,1,android.util.TypedValue.COMPLEX_UNIT_SP);
                    GradientDrawable tagBg = bg(BG,6);
                    TextView tag = add(line,text("",11,MUTED,true),WRAP,WRAP,2);
                    tag.setMaxWidth(dp(isNarrow?72:96));
                    tag.setBackground(tagBg);
                    tag.setPadding(dp(6),dp(2),dp(6),dp(2));
                    GradientDrawable markBg = bg(WHITE,12);
                    markBg.setStroke(strokeW,0xffb9cccb);
                    TextView mark = add(row,text("",15,WHITE,true),dp(21),dp(21),6);
                    mark.setGravity(Gravity.CENTER);
                    mark.setBackground(markBg);
                    h = new LessonHolder(row,rowBg,cover,thumb,pen,title,sub,time,tag,tagBg,mark,markBg);
                    cover.setOnClickListener(v -> { if (h.bound != null) editLesson(h.bound); });
                    row.setTag(h);
                } else {
                    h = (LessonHolder) convert.getTag();
                }

                Lesson lesson = shown.get(i);
                CourseFilter course = courses.get(lesson);
                h.bound = lesson;
                h.lessonId = lesson.id;

                Bitmap cached = covers.get(lesson.id);
                if (cached != null) {
                    h.thumb.setImageBitmap(cached);
                } else {
                    int design = course != null ? course.design : 0;
                    h.thumb.setImageResource(design==0 ? R.drawable.plot : design==1 ? R.drawable.orbit : R.drawable.geometry);
                    setCover(lesson, h.thumb);
                }
                h.pen.setVisibility(lesson.editable ? View.VISIBLE : View.GONE);
                h.cover.setContentDescription(lesson.editable ? "编辑标题和封面" : "查看封面");
                h.title.setText(course != null ? course.heading : lesson.title);
                String details = course != null ? course.details : "";
                if (details.isEmpty()) {
                    h.sub.setVisibility(View.GONE);
                } else {
                    h.sub.setVisibility(View.VISIBLE);
                    h.sub.setText(details);
                }
                h.time.setText(course != null ? course.dateText : "时间未知");
                String status = lesson.uploaded ? "已上传" : lesson.uncertain ? "待核对" : lesson.ready() ? "未上传" : lesson.blocked;
                h.tag.setText(status);
                h.tag.setTextColor(lesson.uploaded ? TEAL : lesson.uncertain ? ERROR : MUTED);
                h.tagBg.setColor(lesson.uploaded ? MINT : lesson.uncertain ? 0xffffeee6 : BG);
                bindChecked(h, picked.contains(lesson), strokeW);
                return h.row;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((v,row,i,id) -> {
            hideKeyboard();
            Lesson lesson = shown.get(i);
            boolean nowChecked;
            if (!picked.remove(lesson)) { picked.add(lesson); nowChecked = true; }
            else nowChecked = false;
            if (row != null && row.getTag() instanceof LessonHolder) {
                bindChecked((LessonHolder) row.getTag(), nowChecked, strokeW);
                updateSummaryOnly();
            } else {
                update();
            }
        });
        LinearLayout actions = add(root,box(false,0),FILL,WRAP,0);
        actions.setBackgroundColor(WHITE);
        actions.setPadding(dp(14),dp(10),dp(14),dp(12));
        actions.setElevation(dp(6));
        send = add(actions,action("上传课堂",TEAL,MINT,this::confirm),0,dp(48),0);
        export = add(actions,action("导出板书",WHITE,TEAL,this::exportOptions),0,dp(48),10);
        icon(send,R.drawable.ic_upload,18,TEAL,false);
        icon(export,R.drawable.ic_download,18,WHITE,false);
        setContentView(root);
        root.setFocusableInTouchMode(true);
        root.requestFocus();
    }

    private void exportOptions() {
        if (busy || picked.isEmpty()) return;
        List<Lesson> selection=new ArrayList<>(picked);
        LinearLayout panel = box(true,20);
        add(panel,text("页面排序",14,MUTED,true),FILL,WRAP,0);
        RadioGroup order = add(panel,new RadioGroup(this),FILL,WRAP,8);
        order.setOrientation(LinearLayout.HORIZONTAL);
        order.setBackground(bg(BG,13));
        order.setPadding(dp(4),dp(4),dp(4),dp(4));
        for (String label:new String[]{"讲课顺序","板书类型"}) {
            RadioButton option = new RadioButton(this);
            option.setId(View.generateViewId());
            option.setButtonDrawable(null);
            option.setGravity(Gravity.CENTER);
            option.setText(label);
            option.setTextSize(14);
            option.setOnCheckedChangeListener((v,on) -> {
                v.setTextColor(on ? WHITE : MUTED);
                v.setBackground(bg(on ? TEAL : BG,10));
            });
            option.setTextColor(MUTED);
            order.addView(option,new RadioGroup.LayoutParams(0,dp(42),1));
        }
        order.check(order.getChildAt(byType?1:0).getId());
        add(panel,text("导出内容（可多选）",14,MUTED,true),FILL,WRAP,14);
        String[] labels={"普通板书","小黑板","课件批注"};
        CheckBox[] choices = new CheckBox[3];
        for (int i=0;i<3;i++) {
            choices[i] = add(panel,new CheckBox(this),FILL,dp(44),0);
            choices[i].setText(labels[i]);
            choices[i].setTextColor(INK);
            choices[i].setTextSize(15);
            choices[i].setChecked(boardTypes[i]);
        }
        LinearLayout pack=add(panel,box(true,8),FILL,WRAP,10);
        pack.setBackground(bg(MINT,14));
        CheckBox archive=add(pack,new CheckBox(this),FILL,WRAP,0);
        archive.setText("按班级打包 ZIP");
        archive.setTextSize(15);
        archive.setTextColor(INK);
        archive.setMinHeight(dp(42));
        archive.setChecked(selection.size()>1);
        add(pack,text("保留 PDF，可分享至企业微信",13,MUTED,false),FILL,WRAP,0)
            .setPadding(dp(8),0,dp(8),dp(6));
        ScrollView scroll=new ScrollView(this);
        scroll.addView(panel);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("导出板书 · "+selection.size()+" 节")
            .setView(scroll).setNegativeButton("取消",null).setPositiveButton("开始导出",null).show();
        dialog.getButton(-1).setOnClickListener(v -> {
            if (busy || !dialog.isShowing()) return;
            boolean[] types={choices[0].isChecked(),choices[1].isChecked(),choices[2].isChecked()};
            if (!types[0] && !types[1] && !types[2]) { toast("请至少选择一种板书"); return; }
            boardTypes=types;
            byType=order.getCheckedRadioButtonId()==order.getChildAt(1).getId();
            dialog.dismiss();
            batch(false,selection,archive.isChecked());
        });
    }

    private void bindChecked(LessonHolder h, boolean checked, int strokeW) {
        h.lastChecked = checked;
        h.rowBg.setColor(checked ? 0xfff1fcf8 : WHITE);
        h.rowBg.setStroke(strokeW, checked ? TEAL : 0xffe6ebef);
        h.mark.setText(checked ? "✓" : "");
        h.markBg.setColor(checked ? TEAL : WHITE);
        h.markBg.setStroke(strokeW, checked ? TEAL : 0xffb9cccb);
        h.mark.setContentDescription(checked ? "已选" : "未选");
    }

    private void updateVisibleCover(String key, Bitmap image) {
        if (listView == null) return;
        for (int i = 0, n = listView.getChildCount(); i < n; i++) {
            View child = listView.getChildAt(i);
            if (child != null && child.getTag() instanceof LessonHolder) {
                LessonHolder h = (LessonHolder) child.getTag();
                if (key.equals(h.lessonId)) h.thumb.setImageBitmap(image);
            }
        }
    }

    private void setCover(Lesson lesson, ImageView view) {
        String key = lesson.id;
        Bitmap cached = covers.get(key);
        if (cached != null) { view.setImageBitmap(cached); return; }
        if (unavailable.contains(key) || !fetching.add(key)) return;
        Classroom session = api;
        background.execute(() -> {
            Bitmap decoded;
            try { decoded = CoverStore.decode(session.cover(lesson), 320); }
            catch (Exception ignored) { decoded = null; }
            Bitmap image = decoded;
            ui(() -> {
                if (api != session) return;
                fetching.remove(key);
                if (image == null) {
                    unavailable.add(key);
                    return;
                }
                covers.put(key, image);
                if (lesson == editing && replacement == null && editImage != null) editImage.setImageBitmap(image);
                // 仅局部刷新可见项中对应的 ImageView，避免整页重排与卡顿
                updateVisibleCover(key, image);
            });
        });
    }

    private void editLesson(Lesson lesson) {
        if (busy) return;
        editing=lesson;
        replacement=null;
        ScrollView scroll=new ScrollView(this);
        LinearLayout panel=box(true,20);
        scroll.addView(panel);
        add(panel,text("标题",14,INK,true),FILL,WRAP,0);
        EditText title=add(panel,field("课堂标题"),FILL,WRAP,8);
        title.setText(lesson.title);
        title.setEnabled(lesson.editable && !lesson.recordId.isEmpty() && !lesson.recordId.equals("null"));
        title.setFilters(new InputFilter[]{new InputFilter.LengthFilter(40)});
        add(panel,text("封面   ·   建议 1200 × 900 像素",14,MUTED,false),FILL,WRAP,16);
        editImage=add(panel,new ImageView(this),FILL,dp(184),8);
        editImage.setBackground(bg(BG,12));
        editImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        editImage.setImageBitmap(covers.get(lesson.id));
        if (covers.get(lesson.id)==null) {
            add(panel,text("暂未获取到原封面",13,MUTED,false),FILL,WRAP,4);
        }
        AlertDialog.Builder builder=new AlertDialog.Builder(this).setTitle(lesson.editable?"编辑课堂":"查看课堂")
            .setView(scroll).setNegativeButton("关闭",null);
        if (lesson.editable) {
            add(panel,action("从相册选择封面",TEAL,MINT,() -> {
                Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*")
                    .addCategory(Intent.CATEGORY_OPENABLE);
                try { startActivityForResult(pick,21); }
                catch (ActivityNotFoundException e) { toast("未找到图片选择器"); }
            }),FILL,WRAP,10);
            builder.setPositiveButton("保存",null);
        }
        AlertDialog dialog=builder.show();
        dialog.setOnDismissListener(d -> { editing=null; editImage=null; replacement=null; });
        if (lesson.editable) dialog.getButton(-1).setOnClickListener(v -> {
            if (busy) return;
            String name=title.getText().toString().trim();
            if (name.isEmpty() || name.length()>40) { title.setError("标题需要 1 至 40 个字"); return; }
            if (name.equals(lesson.title) && replacement==null) { dialog.dismiss(); return; }
            String warning=replacement==null?"将修改爱问云中的课堂标题。":
                "将修改爱问云中的课堂封面，持有图片链接的人可查看。请勿使用含学生隐私的图片。";
            new AlertDialog.Builder(this).setTitle("确认保存到爱问云？").setMessage(warning)
                .setNegativeButton("取消",null).setPositiveButton("保存",(d,w) -> {
                    byte[] image=replacement;
                    dialog.dismiss();
                    start("正在保存课堂信息",false);
                    worker.execute(() -> {
                        try {
                            api.edit(lesson,name,image);
                            ui(() -> {
                                if (image != null) covers.remove(lesson.id);
                                finishTask();
                                toast("已保存");
                                refresh();
                            });
                        } catch (Exception e) {
                            ui(() -> {
                                finishTask();
                                if (e instanceof Classroom.Expired) loginScreen();
                                else update();
                                toast(reason(e));
                            });
                        }
                    });
                }).show();
        });
    }

    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if (request!=21 || result!=RESULT_OK || data==null || data.getData()==null || editing==null) return;
        start("正在处理封面",false);
        worker.execute(() -> {
            try {
                byte[] jpg=CoverStore.prepare(getContentResolver(),data.getData());
                Bitmap image=CoverStore.decode(jpg,800);
                ui(() -> {
                    finishTask();
                    if (editImage!=null) { replacement=jpg; editImage.setImageBitmap(image); }
                });
            } catch (Exception e) { ui(() -> { finishTask(); toast("无法读取这张图片，请重新选择"); }); }
        });
    }

    private TextView compact(String label, Runnable click) {
        TextView v=action(label,TEAL,BG,click);
        v.setSingleLine();
        v.setEllipsize(TextUtils.TruncateAt.END);
        v.setMinHeight(0);
        v.setPadding(dp(3),0,dp(3),0);
        v.setAutoSizeTextTypeUniformWithConfiguration(10,13,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        return v;
    }
    private void choose(int level) {
        hideKeyboard();
        Map<String,Integer> counts=new LinkedHashMap<>();
        String[] none={};
        for (Lesson l:all) {
            CourseFilter c=courses.get(l);
            if (c.matches(selected,level,none)) counts.merge(c.labels[level],1,Integer::sum);
        }
        List<String> keys=new ArrayList<>(counts.keySet());
        if (level==2) keys.sort(Comparator.comparingInt(s -> s.startsWith("第")
            ? Integer.parseInt(s.substring(1,s.length()-1)) : Integer.MAX_VALUE));
        if (level==1) keys.sort(String.CASE_INSENSITIVE_ORDER);
        keys.add(0,"");
        String[] items=new String[keys.size()];
        items[0]="全部"+dimensions[level];
        for (int i=1;i<items.length;i++) items[i]=keys.get(i)+"  ·  "+counts.get(keys.get(i))+" 节";
        new AlertDialog.Builder(this).setTitle("选择"+dimensions[level]+"（当前日期内）")
            .setSingleChoiceItems(items,keys.indexOf(selected[level]),(d,i) -> {
                if (!selected[level].equals(keys.get(i))) {
                    selected[level]=keys.get(i);
                    Arrays.fill(selected,level+1,selected.length,"");
                    filter();
                }
                d.dismiss();
            }).setNegativeButton("取消",null).show();
    }
    private void dates() {
        new AlertDialog.Builder(this).setTitle("课堂日期")
            .setItems(new String[]{"今天","近 7 天","近 30 天","近 90 天","近半年","近一年","近两年","自定义日期范围"},(d,i) -> {
                if (i < 7) {
                    to = LocalDate.now();
                    from = i<4 ? to.minusDays(new int[]{0,6,29,89}[i]) : to.minusMonths(new int[]{6,12,24}[i-4]);
                    Arrays.fill(selected,"");
                    refresh();
                } else {
                    pickDate("开始日期",from,start -> pickDate("结束日期",to.isBefore(start) ? start : to,end -> {
                        if (end.isBefore(start)) { toast("结束日期不能早于开始日期"); return; }
                        from = start;
                        to = end;
                        Arrays.fill(selected,"");
                        refresh();
                    }));
                }
            }).show();
    }
    private void pickDate(String title, LocalDate value, java.util.function.Consumer<LocalDate> done) {
        DatePickerDialog picker = new DatePickerDialog(this,(v,y,m,d) -> done.accept(LocalDate.of(y,m+1,d)),
            value.getYear(),value.getMonthValue()-1,value.getDayOfMonth());
        picker.setTitle(title);
        picker.show();
    }
    private long millis(LocalDate day) {
        return day.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }
    private List<Lesson> load() throws Exception { return api.list(millis(from), millis(to.plusDays(1))-1); }
    private void refresh() {
        hideKeyboard();
        unavailable.clear();
        long days=java.time.temporal.ChronoUnit.DAYS.between(from,to)+1;
        String period=from.format(date)+" 起\n"+to.format(date)+" 止";
        if (to.equals(LocalDate.now())) {
            if (days==1) period="今天";
            else if (days==7 || days==30 || days==90) period="近 "+days+" 天";
            else if (from.equals(to.minusMonths(6))) period="近半年";
            else if (from.equals(to.minusYears(1))) period="近一年";
            else if (from.equals(to.minusYears(2))) period="近两年";
        }
        range.setText(period);
        courses.clear();
        all.clear();
        filter();
        start("正在读取历史课堂",false);
        worker.execute(() -> {
            try {
                List<Lesson> fresh = load();
                try { api.groups(fresh); }
                catch (Classroom.Expired e) { throw e; }
                catch (Exception e) { ui(() -> toast("班级信息暂不可用，可以按课堂名搜索")); }
                // 在后台线程完成 CourseFilter 与展示文案预计算，减轻 UI 主线程负担
                Map<Lesson, CourseFilter> built = new HashMap<>(fresh.size() * 2);
                for (Lesson l : fresh) built.put(l, new CourseFilter(l.title, l.group, l.teacherName, l.date));
                ui(() -> {
                    all.addAll(fresh);
                    courses.putAll(built);
                    filter();
                    finishTask();
                });
            } catch (Exception e) {
                ui(() -> {
                    finishTask();
                    if (e instanceof Classroom.Expired) { loginScreen(); toast(reason(e)); }
                    else hint.setText(reason(e)+"\n请点右上角刷新");
                });
            }
        });
    }
    private void filter() {
        if (query == null) return;
        String rawQuery = CourseFilter.normalize(query.getText().toString()).toLowerCase(Locale.ROOT);
        String[] words = rawQuery.isEmpty() ? new String[0] : CourseFilter.WHITESPACE.split(rawQuery);
        boolean isNarrow = narrow();
        for (int i=0;i<selectors.length;i++) {
            boolean active=!selected[i].isEmpty();
            selectors[i].setText(active ? selected[i] : (isNarrow ? "" : "全部")+dimensions[i]);
            if (selectorActive[i] != active) {
                selectorActive[i] = active;
                selectors[i].setTextColor(active ? TEAL : INK);
                icon(selectors[i],R.drawable.ic_down,14,active ? TEAL : MUTED,true);
                selectors[i].setBackground(bg(active ? MINT : WHITE,10));
            }
        }
        shown.clear();
        for (Lesson l : all) {
            CourseFilter cf = courses.get(l);
            if (cf != null && cf.matches(selected,3,words)) shown.add(l);
        }
        if (!picked.isEmpty()) picked.retainAll(new HashSet<>(shown));
        hint.setVisibility(shown.isEmpty() ? View.VISIBLE : View.GONE);
        hint.setText(all.isEmpty() ? "这段时间没有历史课堂\n可切换日期范围" : "没有匹配的课堂");
        update();
    }
    private void enabled(TextView v, boolean on) {
        v.setEnabled(on);
        v.setAlpha(on ? 1f : 0.45f);
    }
    private void updateSummaryOnly() {
        total.setText("共 "+shown.size()+" 节课"+(picked.isEmpty() ? "" : "   ·   已选 "+picked.size()+" 节"));
        select.setText(!shown.isEmpty() && picked.size() == shown.size() ? "取消全选" : "全选");
        int count = 0;
        for (Lesson l : picked) if (l.ready()) count++;
        send.setText(count > 0 ? "上传 ("+count+")" : "上传课堂");
        enabled(select,!shown.isEmpty());
        enabled(send,count > 0);
        enabled(export,!picked.isEmpty());
    }
    private void update() {
        updateSummaryOnly();
        if (adapter != null) adapter.notifyDataSetChanged();
    }
    private void confirm() {
        List<Lesson> pending = new ArrayList<>();
        StringBuilder names = new StringBuilder();
        for (Lesson l : picked) if (l.ready()) {
            pending.add(l);
            names.append("\n• ").append(l.label());
        }
        if (pending.isEmpty()) return;
        int skip = picked.size() - pending.size();
        new AlertDialog.Builder(this).setTitle("上传 "+pending.size()+" 节历史课堂？")
            .setMessage("上传到「"+api.org+"」的资源管理，机构管理员可查看和分发。"
                +(skip > 0 ? "\n已跳过 "+skip+" 节已上传或不可上传的课堂。" : "")+"\n"+names)
            .setNegativeButton("取消",null).setPositiveButton("确认上传",(d,w) -> batch(true,pending,false)).show();
    }
    private void start(String label, boolean cancellable) {
        busy = true;
        stop = false;
        LinearLayout line = box(false,22);
        add(line,new ProgressBar(this),dp(32),dp(32),0);
        stage = add(line,text(label,15,INK,false),0,WRAP,16);
        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setView(line).setCancelable(false);
        if (cancellable) dialog.setNegativeButton("停止后续课堂",null);
        AlertDialog active = dialog.show();
        progress = active;
        if (cancellable) active.getButton(-2).setOnClickListener(v -> {
            stop = true;
            v.setEnabled(false);
            stage.setText("处理完当前课堂后停止…");
        });
    }
    private void status(String label) { ui(() -> { if (!stop && stage != null) stage.setText(label); }); }
    private void finishTask() {
        busy = false;
        progress.dismiss();
        progress = null;
        stage = null;
    }
    private String reason(Exception e) {
        if (e instanceof Classroom.Problem) return e.getMessage();
        if (e instanceof java.net.SocketTimeoutException) return "连接超时";
        if (e instanceof IOException) return "网络或文件读写失败，请检查网络和存储空间";
        if (e instanceof org.json.JSONException) return "爱问云返回的数据格式有变化";
        return "操作未完成，请稍后重试";
    }
    private void batch(boolean uploading, List<Lesson> lessons, boolean archive) {
        if (busy || lessons.isEmpty()) return;
        Map<Lesson,String> names=new HashMap<>();
        Map<String,Integer> expected=new HashMap<>();
        if (archive) for (Lesson l:lessons) {
            String name=courses.get(l).archiveName();
            names.put(l,name);
            expected.merge(name,1,Integer::sum);
        }
        start(uploading ? "正在核对上传状态" : "正在准备板书",lessons.size() > 1);
        worker.execute(() -> {
            ArrayList<Uri> files = new ArrayList<>();
            Map<String,BoardArchive> groups=new LinkedHashMap<>();
            Map<String,Uri> packages=new LinkedHashMap<>();
            Set<Lesson> done = new HashSet<>();
            StringBuilder report = new StringBuilder();
            int skipped = 0;
            boolean expired = false;
            Future<org.json.JSONObject> prefetchedBoard = null;
            Lesson prefetchedLesson = null;
            try {
                Map<String,Lesson> live = new HashMap<>();
                if (uploading) for (Lesson l : load()) live.put(l.id,l);
                for (int i = 0; i < lessons.size() && !stop; i++) {
                    Lesson l = lessons.get(i);
                    String line = (i+1)+" / "+lessons.size()+"  "+l.title+"\n";
                    try {
                        if (uploading) {
                            Lesson current = live.get(l.id);
                            if (current == null || current.orgId != l.orgId || !current.label().equals(l.label()))
                                throw new Classroom.Problem("课堂有变化，请刷新");
                            if (current.uploaded) {
                                l.uploaded = true;
                                skipped++;
                            } else {
                                if (!current.ready()) throw new Classroom.Problem("权限已变化，请刷新");
                                status(line+"正在上传至机构后台");
                                api.upload(l);
                            }
                        } else {
                            status(line+"正在获取板书");
                            org.json.JSONObject manifest;
                            if (prefetchedBoard != null && prefetchedLesson == l) {
                                try { manifest = prefetchedBoard.get(); }
                                catch (ExecutionException e) {
                                    Throwable cause = e.getCause();
                                    throw cause instanceof Exception ? (Exception) cause : new IOException(cause);
                                } finally {
                                    prefetchedBoard = null;
                                    prefetchedLesson = null;
                                }
                            } else {
                                manifest = api.board(l);
                            }
                            // 当前节开始下载和生成 PDF 时，提前在后台触发下一节的 genBs 合成轮询
                            if (!stop && i + 1 < lessons.size()) {
                                Lesson next = lessons.get(i + 1);
                                prefetchedLesson = next;
                                prefetchedBoard = background.submit(() -> api.board(next));
                            }
                            BoardPdf pdf = new BoardPdf(manifest,byType,boardTypes);
                            Uri file=pdf.save(getContentResolver(),l.title,s -> status(line+s));
                            files.add(file);
                            if (archive) groups.computeIfAbsent(names.get(l),k -> new BoardArchive())
                                .add(l.title,() -> getContentResolver().openInputStream(file));
                        }
                        done.add(l);
                    } catch (Classroom.Expired e) { throw e; }
                    catch (Exception e) {
                        report.append("\n").append(l.title).append(" · ").append(reason(e));
                        if (l.uncertain) {
                            report.append("\n上传结果待核对，已暂停。请刷新后查看。");
                            break;
                        }
                    }
                }
            } catch (Exception e) {
                report.append("\n").append(reason(e));
                expired = e instanceof Classroom.Expired;
            } finally {
                if (prefetchedBoard != null) prefetchedBoard.cancel(true);
            }
            for (Map.Entry<String,BoardArchive> entry:groups.entrySet()) {
                BoardArchive group=entry.getValue();
                String name=entry.getKey();
                if (group.size()<expected.get(name)) name+="（部分）";
                status("正在打包 "+name+" · "+group.size()+" 节");
                try {
                    Uri zip=BoardPdf.saveFile(getContentResolver(),name,".zip","application/zip",group::write);
                    packages.put(name+".zip · "+group.size()+" 节",zip);
                } catch (Exception e) {
                    report.append("\n").append(name).append(" 打包失败，已保留 PDF");
                }
            }
            String title = (uploading ? "已上传 " : "已导出 ")+(done.size()-skipped)+" / "+lessons.size()+" 节";
            if (skipped > 0) report.insert(0,"\n跳过已上传的 "+skipped+" 节");
            if (stop) report.append("\n已停止后续课堂");
            if (!files.isEmpty()) report.insert(0,"保存在「下载 / 爱问云助手」\n");
            if (!packages.isEmpty()) report.insert(0,"已生成 "+packages.size()+" 个班级压缩包\n");
            boolean logout = expired;
            ui(() -> {
                finishTask();
                picked.removeAll(done);
                update();
                if (logout) loginScreen();
                AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle(title)
                    .setPositiveButton("完成",null);
                if (report.length() > 0) dialog.setMessage(report.toString().trim());
                if (!files.isEmpty()) dialog.setNeutralButton("分享 PDF",(d,w) -> share(files));
                if (!packages.isEmpty()) dialog.setNegativeButton("企业微信",null);
                if (uploading && !logout && done.size() != lessons.size())
                    dialog.setNegativeButton("刷新课堂",(d,w) -> refresh());
                AlertDialog result=dialog.show();
                if (!packages.isEmpty()) result.getButton(-2).setOnClickListener(v -> sharePackages(packages));
            });
        });
    }

    private void sharePackages(Map<String,Uri> packages) {
        String[] labels=packages.keySet().toArray(new String[0]);
        new AlertDialog.Builder(this).setTitle("选择分享给企业微信的班级")
            .setItems(labels,(d,i) -> {
                Uri file=packages.get(labels[i]);
                Intent intent=new Intent(Intent.ACTION_SEND).setType("application/zip")
                    .putExtra(Intent.EXTRA_STREAM,file)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).setPackage("com.tencent.wework");
                intent.setClipData(ClipData.newRawUri(labels[i],file));
                try { startActivity(intent); }
                catch (ActivityNotFoundException | SecurityException e) {
                    intent.setPackage(null);
                    toast("无法直达企业微信，请选择分享应用");
                    startActivity(Intent.createChooser(intent,"分享班级板书"));
                }
            }).setNegativeButton("取消",null).show();
    }

    private void share(ArrayList<Uri> files) {
        Intent intent = new Intent(files.size() > 1 ? Intent.ACTION_SEND_MULTIPLE : Intent.ACTION_SEND);
        intent.setType("application/pdf");
        if (files.size() > 1) intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM,files);
        else intent.putExtra(Intent.EXTRA_STREAM,files.get(0));
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startActivity(Intent.createChooser(intent,"分享板书")); }
        catch (ActivityNotFoundException e) { toast("未找到可分享 PDF 的应用"); }
    }
}
