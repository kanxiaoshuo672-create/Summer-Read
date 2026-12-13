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
        System.out.println("RESULT "+passed+" passed, "+failed+" failed (host JVM structure only)");
        if(failed>0)System.exit(1);
    }
}
