package com.dsh.watchreader;

import com.dsh.watchreader.engine.ChineseTypography;
import android.text.*;
import android.text.style.*;
import java.lang.reflect.Field;
import java.util.*;

/** Structural regression suite, NOT an Android TextLine or pixel renderer. */
public final class TypographyTest {
    interface Test { void run() throws Exception; }
    static int passed, failed;
    static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
    static void test(String name, Test body) {
        try { body.run(); passed++; System.out.println("PASS " + name); }
        catch (Throwable e) { failed++; System.out.println("FAIL " + name + ": " + e); }
    }
    static SpannableStringBuilder apply(CharSequence text) {
        SpannableStringBuilder display = new SpannableStringBuilder(text);
        return (SpannableStringBuilder) ChineseTypography.apply(display, new TextPaint(), 240);
    }
    static SpannableStringBuilder apply(CharSequence text,int width,float textSize) {
        SpannableStringBuilder display = new SpannableStringBuilder(text);
        TextPaint paint = new TextPaint(); paint.setTextSize(textSize);
        return (SpannableStringBuilder) ChineseTypography.apply(display, paint, width);
    }
    static ReplacementSpan[] replacements(Spanned text) {
        ReplacementSpan[] result = text.getSpans(0,text.length(),ReplacementSpan.class);
        Arrays.sort(result, Comparator.comparingInt(text::getSpanStart));
        return result;
    }
    static Spanned inner(ReplacementSpan replacement) throws Exception {
        Field f = replacement.getClass().getDeclaredField("run"); f.setAccessible(true);
        return (Spanned) f.get(replacement);
    }
    static boolean boundary(CharSequence s,int offset) {
        return offset==0 || offset==s.length() || !(Character.isHighSurrogate(s.charAt(offset-1)) && Character.isLowSurrogate(s.charAt(offset)));
    }
    static void invariants(Spanned text) throws Exception {
        int previous=0;
        for (ReplacementSpan r:replacements(text)) {
            int a=text.getSpanStart(r), b=text.getSpanEnd(r);
            check(a>=previous && b>a,"replacement groups overlap or are empty"); previous=b;
            check(boundary(text,a)&&boundary(text,b),"replacement split UTF-16 surrogate pair");
            check(text.nextSpanTransition(a,b,CharacterStyle.class)==b,
                    "internal CharacterStyle transition in ["+a+","+b+") '"+text.toString().substring(a,b)+"'");
            for(CharacterStyle style:text.getSpans(a,b,CharacterStyle.class))
                check(style==r,"outer CharacterStyle still overlaps replacement: "+style.getClass().getSimpleName());
            Spanned run=inner(r);
            check(run.toString().equals(text.toString().substring(a,b)),"nested text mismatch");
            check(run.getSpans(0,run.length(),ParagraphStyle.class).length==0,"paragraph style leaked into nested layout");
        }
    }
    static void groups(String text,String... expected) throws Exception {
        SpannableStringBuilder out=apply(text);
        check(out.toString().equals(text),"text changed");
        ReplacementSpan[] rs=replacements(out);
        check(rs.length==expected.length,"expected "+Arrays.toString(expected)+", group count="+rs.length);
        for(int i=0;i<rs.length;i++)
            check(inner(rs[i]).toString().equals(expected[i]),"unexpected group "+inner(rs[i]));
        invariants(out);
    }
    static float scale(ReplacementSpan replacement) throws Exception {
        Field f=replacement.getClass().getDeclaredField("scale");f.setAccessible(true);
        return f.getFloat(replacement);
    }
    static List<int[]> ranges(Spanned text,CharacterStyle original) {
        List<int[]> result=new ArrayList<>();
        for(CharacterStyle s:text.getSpans(0,text.length(),CharacterStyle.class))
            if(s.getUnderlying()==original)result.add(new int[]{text.getSpanStart(s),text.getSpanEnd(s),text.getSpanFlags(s)});
        result.sort(Comparator.comparingInt(a->a[0])); return result;
    }
    static void assertRanges(Spanned text,CharacterStyle original,int flags,int... pairs) {
        List<int[]> actual=ranges(text,original);
        check(actual.size()*2==pairs.length,"style range count: "+actual.size()+", expected "+pairs.length/2);
        for(int i=0;i<actual.size();i++) {
            int[] r=actual.get(i);
            check(r[0]==pairs[2*i]&&r[1]==pairs[2*i+1]&&r[2]==flags,"incorrect clipped range/flags: "+Arrays.toString(r));
        }
    }
    static final class Paragraph implements ParagraphStyle {}
    public static void main(String[] args) {
        test("stub substring clipping, identity and independent containers",()->{
            SpannableStringBuilder s=new SpannableStringBuilder("abcdef");
            StyleSpan style=new StyleSpan(1); s.setSpan(style,1,5,33);
            Spanned part=(Spanned)s.subSequence(2,4);
            assertRanges(part,style,33,0,2);
            ((SpannableStringBuilder)part).removeSpan(style);
            assertRanges(s,style,33,1,5);
            s.setSpan(style,0,1,33); assertRanges(s,style,33,0,1);
            check(s.getSpans(1,3,StyleSpan.class).length==0,"nonempty adjacent spans must not intersect");
        });
        test("stub CharacterStyle.wrap retains metric type and delegates recursively",()->{
            StyleSpan original=new StyleSpan(2);
            CharacterStyle a=CharacterStyle.wrap(original),b=CharacterStyle.wrap(a);
            check(a!=b&&a!=original&&b.getUnderlying()==original,"wrappers must have independent identity");
            check(b instanceof MetricAffectingSpan,"metric wrapper lost metric type");
            TextPaint p=new TextPaint(); b.updateDrawState(p); check(p.style==2,"wrapper did not delegate draw state");
            ((MetricAffectingSpan)b).updateMeasureState(p); check(p.style==2,"wrapper did not delegate measurement");
        });
        test("人！」 atomic run",()->groups("人！」","人！」"));
        test("吗！？ atomic run",()->groups("吗！？","吗！？"));
        test("screenshot sentence one",()->groups("啊，准确来说，不是陌生人！」","啊，","说，","人！」"));
        test("screenshot sentence two",()->groups("哎，意思是虽然住在隔壁，但彼此就像陌生人一样吗！？","哎，","壁，","吗！？"));
        test("Chinese and English punctuation",()->groups("甲，乙。 A!? (B) C,D;","甲，","乙。","A!?","(B)","C,","D;"));
        test("emoji stays whole",()->groups("😀！？甲「😀」乙","😀！？","「😀」"));
        test("plain text and paragraph boundaries",()->{
            groups("普通中文 abc 😀"); groups("甲\n！乙\n「\n丙"); groups("");
        });
        test("inner compression survives while outer transitions disappear",()->{
            SpannableStringBuilder out=apply("人！」"); invariants(out);
            Spanned run=inner(replacements(out)[0]);
            ScaleXSpan[] scale=run.getSpans(0,run.length(),ScaleXSpan.class);
            check(scale.length==1,"compression style missing");
            check(run.getSpanStart(scale[0])==1&&run.getSpanEnd(scale[0])==2&&scale[0].getScaleX()==.8f,"compression changed");
        });
        test("outside StyleSpan retained on both sides, input untouched",()->{
            SpannableStringBuilder original=new SpannableStringBuilder("前人！」后");
            StyleSpan style=new StyleSpan(1); original.setSpan(style,0,5,18);
            SpannableStringBuilder out=apply(original); invariants(out);
            check(original.toString().equals("前人！」后")&&out.toString().equals(original.toString()),"original text changed");
            assertRanges(original,style,18,0,5);
            check(replacements(original).length==0,"input spans mutated");
            assertRanges(out,style,18,0,1,4,5);
            assertRanges(inner(replacements(out)[0]),style,18,0,3);
            for(CharacterStyle s:out.getSpans(0,5,CharacterStyle.class))if(s.getUnderlying()==style) {
                TextPaint p=new TextPaint();s.updateDrawState(p);check(p.style==1,"outside style lost behavior");
            }
        });
        test("search BackgroundColorSpan moved inside and outside retained",()->{
            SpannableStringBuilder text=new SpannableStringBuilder("前人！」后");
            BackgroundColorSpan search=new BackgroundColorSpan(0xff123456); text.setSpan(search,2,5,33);
            SpannableStringBuilder out=apply(text); invariants(out);
            assertRanges(out,search,33,4,5); Spanned run=inner(replacements(out)[0]);
            assertRanges(run,search,33,1,3);
            TextPaint p=new TextPaint();
            for(CharacterStyle s:run.getSpans(0,3,CharacterStyle.class))if(s.getUnderlying()==search)s.updateDrawState(p);
            check(p.bgColor==0xff123456,"nested search color lost");
        });
        test("style spanning multiple groups preserves all fragments",()->{
            SpannableStringBuilder text=new SpannableStringBuilder("前人！」中吗！？后");
            StyleSpan style=new StyleSpan(2);text.setSpan(style,0,9,33);
            SpannableStringBuilder out=apply(text);invariants(out);
            check(replacements(out).length==2,"two groups required");
            assertRanges(out,style,33,0,1,4,5,8,9);
            for(ReplacementSpan r:replacements(out))assertRanges(inner(r),style,33,0,3);
        });
        test("paragraph style retained outside and stripped inside",()->{
            SpannableStringBuilder text=new SpannableStringBuilder("前人！」后");
            Paragraph paragraph=new Paragraph();text.setSpan(paragraph,0,5,Spanned.SPAN_PARAGRAPH);
            SpannableStringBuilder out=apply(text);invariants(out);
            check(out.getSpanStart(paragraph)==0&&out.getSpanEnd(paragraph)==5&&out.getSpanFlags(paragraph)==51,"outer paragraph span changed");
        });
        test("styles ending/starting at group edges remain outside",()->{
            SpannableStringBuilder text=new SpannableStringBuilder("前人！」后");
            StyleSpan left=new StyleSpan(1),right=new StyleSpan(2);
            text.setSpan(left,0,1,33);text.setSpan(right,4,5,33);
            SpannableStringBuilder out=apply(text);invariants(out);
            check(out.getSpanStart(left)==0&&out.getSpanEnd(right)==5,"adjacent style identity/range changed");
            assertRanges(inner(replacements(out)[0]),left,33);
            assertRanges(inner(replacements(out)[0]),right,33);
        });

        test("full-width punctuation coverage",()->{
            groups("甲，乙。丙、丁！戊？己：庚；辛","甲，","乙。","丙、","丁！","戊？","己：","庚；");
            groups("点．～·—结束","点．～·—");
            groups("格％壬‰癸℃子￥丑","格％","壬‰","癸℃","子￥");
        });
        test("Chinese quotation marks and nested combinations",()->{
            groups("他说：“你好。”她说：‘再见。’",
                    "说：","“你","好。”","说：","‘再","见。’");
            groups("「『嵌套』」","「『嵌","套』」");
        });
        test("single and double book-title marks",()->{
            groups("读《三国演义》和〈短篇〉","《三","义》","〈短","篇〉");
        });
        test("repeated ellipsis is one run when it fits",()->{
            groups("甲……乙","甲……");
            groups("甲‥‥乙","甲‥‥");
            groups("甲⋯⋯乙","甲⋯⋯");
        });
        test("Chinese, English and numeric runs",()->{
            groups("第12章，Hello，world！ 3.5元。","章，","o，","d！","3.","元。");
            groups("版本9.6.7，共12章。","9.","6.","7，","章。");
        });
        test("punctuation around emoji keeps surrogate pairs",()->{
            groups("😀！？😀“好”","😀！？","“好”");
            groups("😀”","😀”");
        });
        test("bold italic underline size highlight and superscript together",()->{
            String raw="前文A！”后";
            SpannableStringBuilder text=new SpannableStringBuilder(raw);
            StyleSpan bold=new StyleSpan(1); text.setSpan(bold,0,6,33);
            StyleSpan italic=new StyleSpan(2); text.setSpan(italic,3,6,33);
            UnderlineSpan underline=new UnderlineSpan(); text.setSpan(underline,2,5,33);
            RelativeSizeSpan size=new RelativeSizeSpan(1.25f); text.setSpan(size,3,6,33);
            BackgroundColorSpan highlight=new BackgroundColorSpan(0xff123456); text.setSpan(highlight,4,6,33);
            SuperscriptSpan superscript=new SuperscriptSpan(); text.setSpan(superscript,4,5,33);
            SpannableStringBuilder out=apply(text); invariants(out);
            check(replacements(out).length==1,"multi-style punctuation group");
            assertRanges(out,bold,33,0,2,5,6);
            assertRanges(out,italic,33,5,6);
            assertRanges(out,underline,33);
            assertRanges(out,size,33,5,6);
            assertRanges(out,highlight,33,5,6);
            assertRanges(out,superscript,33);
            Spanned run=inner(replacements(out)[0]);
            assertRanges(run,bold,33,0,3);
            assertRanges(run,italic,33,1,3);
            assertRanges(run,underline,33,0,3);
            assertRanges(run,size,33,1,3);
            assertRanges(run,highlight,33,2,3);
            assertRanges(run,superscript,33,2,3);
            TextPaint boldPaint=new TextPaint();
            for(CharacterStyle s:run.getSpans(0,run.length(),CharacterStyle.class))
                if(s.getUnderlying()==bold)s.updateDrawState(boldPaint);
            check(boldPaint.style==1,"bold style lost inside punctuation group");
            TextPaint highlightPaint=new TextPaint();
            for(CharacterStyle s:run.getSpans(0,run.length(),CharacterStyle.class))
                if(s.getUnderlying()==highlight)s.updateDrawState(highlightPaint);
            check(highlightPaint.bgColor==0xff123456,"search highlight lost inside punctuation group");
        });
        test("LeadingMarginSpan stays outside the replacement run",()->{
            SpannableStringBuilder text=new SpannableStringBuilder("前人！」后");
            LeadingMarginSpan.Standard margin=new LeadingMarginSpan.Standard(40,0);
            text.setSpan(margin,0,5,Spanned.SPAN_PARAGRAPH);
            SpannableStringBuilder out=apply(text);invariants(out);
            check(out.getSpanStart(margin)==0&&out.getSpanEnd(margin)==5&&out.getSpanFlags(margin)==51,
                    "outer LeadingMarginSpan changed");
            check(inner(replacements(out)[0]).getSpans(0,3,LeadingMarginSpan.class).length==0,
                    "LeadingMarginSpan leaked into nested layout");
        });
        test("long punctuation chain splits without extreme compression",()->{
            String raw="！".repeat(120);
            SpannableStringBuilder out=apply(raw,240,24f);invariants(out);
            ReplacementSpan[] rs=replacements(out);
            check(rs.length>1,"long chain should be split into bounded runs");
            for(ReplacementSpan r:rs)
                check(scale(r)>=.5f,"punctuation run scaled below 50%: "+scale(r));
        });
        test("paragraph line breaks of several Unicode kinds are never crossed",()->{
            groups("甲，\r\n！乙\u2028「\n丙\u2029！","甲，");
        });
        test("font-like metric span retains its measurement behavior",()->{
            SpannableStringBuilder text=new SpannableStringBuilder("甲！”乙");
            StyleSpan font=new StyleSpan(2); text.setSpan(font,0,4,33);
            SpannableStringBuilder out=apply(text);invariants(out);
            assertRanges(out,font,33,3,4);
            Spanned run=inner(replacements(out)[0]);
            assertRanges(run,font,33,0,3);
            TextPaint p=new TextPaint();
            for(CharacterStyle s:run.getSpans(0,run.length(),CharacterStyle.class))
                if(s.getUnderlying()==font)((MetricAffectingSpan)s).updateMeasureState(p);
            check(p.style==2,"metric style lost inside punctuation group");
        });
        System.out.println("RESULT "+passed+" passed, "+failed+" failed (host JVM structure only)");
        if(failed>0)System.exit(1);
    }
}
