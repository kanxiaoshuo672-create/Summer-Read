#!/usr/bin/env python3
"""Compile the real ChineseTypography with minimal host-only Android doubles.
No Android SDK, adb, Gradle, network or third-party Python dependencies needed.
"""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
SOURCE = 'src/com/dsh/watchreader/engine/ChineseTypography'
KOTLIN_SOURCE = SOURCE + '.kt'
JAVA_SOURCE = SOURCE + '.java'
STUBS = {
'android/graphics/Paint.java': '''package android.graphics;
public class Paint {
 public static class FontMetricsInt {}
 private float textSize;
 public float getTextSize() { return textSize; }
 public void setTextSize(float size) { textSize=size; }
 public int getFontMetricsInt(FontMetricsInt fm) { return 10; }
}''',
'android/graphics/Canvas.java': '''package android.graphics;
public class Canvas {
 public void save() {} public void restore() {}
 public void translate(float x,float y) {} public void scale(float x,float y) {}
}''',
'android/text/TextPaint.java': '''package android.text;
public class TextPaint extends android.graphics.Paint {
 public float textScaleX=1; public int bgColor; public int style;
 public TextPaint() {} public TextPaint(TextPaint p) { textScaleX=p.textScaleX; bgColor=p.bgColor; style=p.style; }
}''',
'android/text/Spanned.java': '''package android.text;
public interface Spanned extends CharSequence {
 int SPAN_EXCLUSIVE_EXCLUSIVE=33, SPAN_INCLUSIVE_INCLUSIVE=18, SPAN_PARAGRAPH=51;
 <T> T[] getSpans(int start,int end,Class<T> kind);
 int getSpanStart(Object span); int getSpanEnd(Object span); int getSpanFlags(Object span);
 int nextSpanTransition(int start,int limit,Class kind);
}''',
'android/text/SpannableStringBuilder.java': '''package android.text;
import java.util.*;
import java.lang.reflect.Array;
public class SpannableStringBuilder implements Spanned {
 private final String text;
 private static class Entry {
  Object span; int start,end,flags;
  Entry(Object s,int a,int b,int f) { span=s;start=a;end=b;flags=f; }
 }
 private final List<Entry> spans=new ArrayList<>();
 public SpannableStringBuilder(CharSequence source) { this(source,0,source.length()); }
 public SpannableStringBuilder(CharSequence source,int start,int end) {
  text=source.toString().substring(start,end);
  if(source instanceof Spanned) {
   Spanned s=(Spanned)source;
   for(Object o:s.getSpans(start,end,Object.class)) {
    int a=Math.max(start,s.getSpanStart(o))-start;
    int b=Math.min(end,s.getSpanEnd(o))-start;
    if(a==b && (s.getSpanFlags(o)&0x33)==SPAN_EXCLUSIVE_EXCLUSIVE) continue;
    setSpan(o,a,b,s.getSpanFlags(o));
   }
  }
 }
 public int length(){return text.length();} public char charAt(int i){return text.charAt(i);}
 public String toString(){return text;}
 public CharSequence subSequence(int a,int b){return new SpannableStringBuilder(this,a,b);}
 public void setSpan(Object s,int a,int b,int flags){
  if(a<0||b<a||b>length())throw new IndexOutOfBoundsException();
  // Android stores one interval per object identity.
  removeSpan(s); spans.add(new Entry(s,a,b,flags));
 }
 public void removeSpan(Object s){spans.removeIf(e->e.span==s);}
 public int getSpanStart(Object s){for(Entry e:spans)if(e.span==s)return e.start;return -1;}
 public int getSpanEnd(Object s){for(Entry e:spans)if(e.span==s)return e.end;return -1;}
 public int getSpanFlags(Object s){for(Entry e:spans)if(e.span==s)return e.flags;return 0;}
 @SuppressWarnings("unchecked") public <T>T[] getSpans(int a,int b,Class<T> type){
  List<T> result=new ArrayList<>();
  for(Entry e:spans){
   if(e.start>b||e.end<a)continue;
   if(e.start!=e.end && a!=b && (e.start==b||e.end==a))continue;
   if(type.isInstance(e.span))result.add(type.cast(e.span));
  }
  return result.toArray((T[])Array.newInstance(type,result.size()));
 }
 public int nextSpanTransition(int start,int limit,Class type){
  for(Entry e:spans)if(type==null||type.isInstance(e.span)){
   if(e.start>start&&e.start<limit)limit=e.start;
   if(e.end>start&&e.end<limit)limit=e.end;
  }
  return limit;
 }
}''',
'android/text/style/CharacterStyle.java': '''package android.text.style;
import android.text.TextPaint;
public abstract class CharacterStyle {
 public abstract void updateDrawState(TextPaint p);
 public CharacterStyle getUnderlying(){return this;}
 public static CharacterStyle wrap(CharacterStyle s){
  return s instanceof MetricAffectingSpan ? new MetricWrapper((MetricAffectingSpan)s) : new Wrapper(s);
 }
 private static class Wrapper extends CharacterStyle {
  final CharacterStyle s; Wrapper(CharacterStyle s){this.s=s;}
  public void updateDrawState(TextPaint p){s.updateDrawState(p);}
  public CharacterStyle getUnderlying(){return s.getUnderlying();}
 }
 private static class MetricWrapper extends MetricAffectingSpan {
  final MetricAffectingSpan s; MetricWrapper(MetricAffectingSpan s){this.s=s;}
  public void updateDrawState(TextPaint p){s.updateDrawState(p);}
  public void updateMeasureState(TextPaint p){s.updateMeasureState(p);}
  public CharacterStyle getUnderlying(){return s.getUnderlying();}
 }
}''',
'android/text/style/MetricAffectingSpan.java': '''package android.text.style;
public abstract class MetricAffectingSpan extends CharacterStyle {
 public abstract void updateMeasureState(android.text.TextPaint p);
}''',
'android/text/style/ReplacementSpan.java': '''package android.text.style;
import android.graphics.*;
public abstract class ReplacementSpan extends MetricAffectingSpan {
 public void updateDrawState(android.text.TextPaint p){} public void updateMeasureState(android.text.TextPaint p){}
 public abstract int getSize(Paint p,CharSequence t,int s,int e,Paint.FontMetricsInt fm);
 public abstract void draw(Canvas c,CharSequence t,int s,int e,float x,int top,int y,int bottom,Paint p);
}''',
'android/text/style/ScaleXSpan.java': '''package android.text.style;
public class ScaleXSpan extends MetricAffectingSpan {
 private final float scale; public ScaleXSpan(float s){scale=s;} public float getScaleX(){return scale;}
 public void updateDrawState(android.text.TextPaint p){p.textScaleX*=scale;}
 public void updateMeasureState(android.text.TextPaint p){p.textScaleX*=scale;}
}''',
'android/text/style/StyleSpan.java': '''package android.text.style;
public class StyleSpan extends MetricAffectingSpan {
 private final int style; public StyleSpan(int s){style=s;} public int getStyle(){return style;}
 public void updateDrawState(android.text.TextPaint p){p.style=style;}
 public void updateMeasureState(android.text.TextPaint p){p.style=style;}
}''',
'android/text/style/UnderlineSpan.java': '''package android.text.style;
public class UnderlineSpan extends CharacterStyle {
 public void updateDrawState(android.text.TextPaint p) {}
}''',
'android/text/style/RelativeSizeSpan.java': '''package android.text.style;
public class RelativeSizeSpan extends MetricAffectingSpan {
 private final float scale; public RelativeSizeSpan(float s){scale=s;} public float getSizeChange(){return scale;}
 public void updateDrawState(android.text.TextPaint p){p.textScaleX*=scale;}
 public void updateMeasureState(android.text.TextPaint p){p.textScaleX*=scale;}
}''',
'android/text/style/SuperscriptSpan.java': '''package android.text.style;
public class SuperscriptSpan extends MetricAffectingSpan {
 public void updateDrawState(android.text.TextPaint p){}
 public void updateMeasureState(android.text.TextPaint p){}
}''',
'android/text/style/SubscriptSpan.java': '''package android.text.style;
public class SubscriptSpan extends MetricAffectingSpan {
 public void updateDrawState(android.text.TextPaint p){}
 public void updateMeasureState(android.text.TextPaint p){}
}''',
'android/text/style/LeadingMarginSpan.java': '''package android.text.style;
public interface LeadingMarginSpan extends ParagraphStyle {
 class Standard implements LeadingMarginSpan {
  private final int first;
  public Standard(int first, int rest){this.first=first;}
  public int getFirst(){return first;}
 }
}''',
'android/text/style/BackgroundColorSpan.java': '''package android.text.style;
public class BackgroundColorSpan extends CharacterStyle {
 private final int color; public BackgroundColorSpan(int c){color=c;}
 public void updateDrawState(android.text.TextPaint p){p.bgColor=color;}
}''',
'android/text/style/ParagraphStyle.java': 'package android.text.style; public interface ParagraphStyle {}',
'android/text/Layout.java': '''package android.text;
public class Layout {
 public static final int BREAK_STRATEGY_SIMPLE=0;
 // Deliberately synthetic metrics: the suite makes no rendering claims.
 public static float getDesiredWidth(CharSequence s,TextPaint p){return s.length()*Math.max(1f,p.getTextSize());}
}''',
'android/text/StaticLayout.java': '''package android.text;
public class StaticLayout extends Layout {
 public int getLineBaseline(int i){return 10;} public void draw(android.graphics.Canvas c){}
 public static class Builder {
  public static Builder obtain(CharSequence s,int a,int b,TextPaint p,int w){return new Builder();}
  public Builder setIncludePad(boolean b){return this;} public Builder setBreakStrategy(int b){return this;}
  public StaticLayout build(){return new StaticLayout();}
 }
}''',
}


def run(label, source_name, source):
    with tempfile.TemporaryDirectory(prefix='typography-jvm-') as tmp:
        base = Path(tmp)
        for name, content in STUBS.items():
            path = base / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(content, encoding='utf-8')
        prod = base / source_name
        prod.parent.mkdir(parents=True, exist_ok=True)
        prod.write_text(source, encoding='utf-8')
        test = Path(__file__).with_name('TypographyTest.java')
        classes = base / 'classes'
        javac = ['javac', '-encoding', 'UTF-8', '-d', str(classes)]
        stubs = [str(base / name) for name in STUBS]
        if prod.suffix == '.kt':
            subprocess.run([*javac, *stubs], check=True)
            kotlin_classes = base / 'kotlin-classes'
            subprocess.run(['kotlinc', '-classpath', str(classes), '-d', str(kotlin_classes), str(prod)], check=True)
            classpath = os.pathsep.join(map(str, (classes, kotlin_classes)))
            subprocess.run([*javac, '-classpath', classpath, str(test)], check=True)
            launcher = 'kotlin'
        else:
            subprocess.run([*javac, *stubs, str(prod), str(test)], check=True)
            classpath = str(classes)
            launcher = 'java'
        print('\n=== ' + label + ' ===', flush=True)
        result = subprocess.run([launcher, '-cp', classpath, 'com.dsh.watchreader.TypographyTest'], text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        print(result.stdout, end='', flush=True)
        return result


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--compare-head',action='store_true',help='Require regression failures on git HEAD and success on working tree')
    args=parser.parse_args()
    if args.compare_head:
        revision=subprocess.check_output(['git','rev-parse','HEAD'],cwd=ROOT,text=True).strip()
        sources = subprocess.check_output(
            ['git', 'ls-tree', '-r', '--name-only', revision, KOTLIN_SOURCE, JAVA_SOURCE], cwd=ROOT, text=True
        ).splitlines()
        original_path = next((path for path in (KOTLIN_SOURCE, JAVA_SOURCE) if path in sources), None)
        if original_path is None:
            raise SystemExit('ERROR: HEAD has no ChineseTypography source')
        original = subprocess.check_output(['git', 'show', f'{revision}:{original_path}'], cwd=ROOT, text=True)
        before = run('original git HEAD ' + revision, original_path, original)
        if before.returncode == 0:
            raise SystemExit('ERROR: HEAD unexpectedly passed; regression was not reproduced')
        # Compilation errors never qualify: both compilers use check=True. Require the
        # actual invariant diagnostic, rather than accepting an unrelated crash.
        if 'internal CharacterStyle transition' not in before.stdout:
            raise SystemExit('ERROR: HEAD failed without reproducing the target invariant')
    after = run('working tree', KOTLIN_SOURCE, (ROOT / KOTLIN_SOURCE).read_text(encoding='utf-8'))
    if after.returncode:
        raise SystemExit(after.returncode)
    print('PASS: HEAD regression reproduced; working tree passed.' if args.compare_head else 'PASS: working tree passed.')


if __name__=='__main__':
    main()
