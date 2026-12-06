package com.pinpop.androidmapsummaryfixture.tests;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.KeyCharacterMap;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.accessibilityservice.AccessibilityServiceInfo;
import java.io.File;
import java.io.FileOutputStream;

/** Instrumentation targets only the disposable offline emulator fixture package. */
public final class AndroidMapSummaryInstrumentation extends Instrumentation {
  private UiAutomation ui;
  private String matrix;
  private int passed;
  private final StringBuilder evidence = new StringBuilder();
  @Override public void onCreate(Bundle args) { super.onCreate(args); matrix = args.getString("matrix", "full"); start(); }
  private AccessibilityNodeInfo find(AccessibilityNodeInfo node, String label) {
    if (node == null) return null;
    String id = node.getViewIdResourceName();
    if (label.contentEquals(node.getContentDescription() == null ? "" : node.getContentDescription()) ||
        label.contentEquals(node.getText() == null ? "" : node.getText()) ||
        label.equals(id) || id != null && id.endsWith("/" + label)) return node;
    for (int i=0;i<node.getChildCount();i++) { AccessibilityNodeInfo found = find(node.getChild(i), label); if(found != null) return found; }
    return null;
  }
  private AccessibilityNodeInfo find(String label) { return find(ui.getRootInActiveWindow(), label); }
  private AccessibilityNodeInfo await(String label) {
    long until = SystemClock.uptimeMillis()+20000;
    do { AccessibilityNodeInfo node=find(label); if(node!=null) return node; SystemClock.sleep(100); } while(SystemClock.uptimeMillis()<until);
    throw new AssertionError("Missing: "+label);
  }
  private void click(String label) {
    AccessibilityNodeInfo node=await(label);
    while(node!=null&&!node.isClickable()) node=node.getParent();
    check(node!=null&&node.isEnabled()&&node.performAction(AccessibilityNodeInfo.ACTION_CLICK), "activate "+label);
    SystemClock.sleep(250);
  }
  private Rect bounds(String label) { Rect r=new Rect(); await(label).getBoundsInScreen(r); return r; }
  private Rect settled() {
    Rect previous = bounds("map-compact-place-summary"); int stable=0;
    for(int i=0;i<35;i++) {
      SystemClock.sleep(150); Rect current=bounds("map-compact-place-summary");
      if(current.equals(previous)) stable++; else stable=0;
      if(stable>=3) return current;
      previous=current;
    }
    throw new AssertionError("Sheet bounds did not settle: "+previous);
  }
  private void check(boolean condition, String label) { if(!condition) throw new AssertionError(label); }
  private void closeTo(Rect a, Rect b, String label) {
    check(Math.abs(a.top-b.top)<=4&&Math.abs(a.bottom-b.bottom)<=4&&Math.abs(a.height()-b.height())<=4, label+": "+a+" vs "+b);
  }
  private void drag(float fromX,float fromY,float toX,float toY,int steps,int pause,boolean cancel) {
    long down=SystemClock.uptimeMillis();
    for(int step=0;step<=steps;step++) {
      int action=step==0?MotionEvent.ACTION_DOWN:step==steps?(cancel?MotionEvent.ACTION_CANCEL:MotionEvent.ACTION_UP):MotionEvent.ACTION_MOVE;
      MotionEvent event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,fromX+(toX-fromX)*step/steps,fromY+(toY-fromY)*step/steps,0);
      event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
      try { check(ui.injectInputEvent(event,true),"inject MotionEvent"); } finally { event.recycle(); }
      SystemClock.sleep(pause);
    }
    SystemClock.sleep(250);
  }
  private void handleDrag(boolean upward, boolean cancel, boolean flick) {
    Rect r=bounds("android-map-summary-handle");
    Rect sheet=settled();
    float distance=Math.max(280,Math.min(360,sheet.height()*0.8f));
    float to=upward?Math.max(30,r.centerY()-distance):Math.min(bounds("android-map-sheet-frame").bottom-4,r.centerY()+distance);
    drag(r.centerX(),r.centerY(),r.centerX(),to,flick?5:24,flick?8:18,cancel);
  }
  private void back() {
    long down = SystemClock.uptimeMillis();
    for(int action:new int[]{KeyEvent.ACTION_DOWN,KeyEvent.ACTION_UP}) {
      KeyEvent event = new KeyEvent(down,SystemClock.uptimeMillis(),action,KeyEvent.KEYCODE_BACK,0,0,
        KeyCharacterMap.VIRTUAL_KEYBOARD,0,KeyEvent.FLAG_FROM_SYSTEM,InputDevice.SOURCE_KEYBOARD);
      check(ui.injectInputEvent(event,true),"inject Back action "+action);
      SystemClock.sleep(30);
    }
    SystemClock.sleep(300);
  }
  private void capture(String name) throws Exception {
    Bitmap bitmap=ui.takeScreenshot(); check(bitmap!=null,"screenshot");
    try(FileOutputStream stream=new FileOutputStream(new File(getTargetContext().getExternalFilesDir(null),name+".png"))) {
      bitmap.compress(Bitmap.CompressFormat.PNG,100,stream);
    }
  }
  private void pass(String value) { passed++; evidence.append("PASS ").append(value).append('\n'); }
  private void describe(AccessibilityNodeInfo node) {
    if (node == null) return;
    Rect rect = new Rect(); node.getBoundsInScreen(rect);
    evidence.append("NODE ").append(node.getViewIdResourceName()).append(' ')
      .append(node.getText()).append(' ').append(node.getContentDescription()).append(' ')
      .append(rect).append('\n');
    for (int i=0;i<node.getChildCount();i++) describe(node.getChild(i));
  }
  @Override public void onStart() {
    Bundle result=new Bundle();
    try {
      check("com.pinpop.androidmapsummaryfixture".equals(getTargetContext().getPackageName()),"dedicated target package");
      // Test ordinary touch input independently of any accessibility service saved in the AVD.
      ui=getUiAutomation();
      AccessibilityServiceInfo info=ui.getServiceInfo(); info.flags|=AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS; ui.setServiceInfo(info);
      Intent intent=getTargetContext().getPackageManager().getLaunchIntentForPackage("com.pinpop.androidmapsummaryfixture");
      check(intent!=null,"fixture installed"); intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); getTargetContext().startActivity(intent);
      await("도토리 핀 1"); click("도토리 핀 1"); await("요약 상태 접힘"); Rect compact=settled();
      check(bounds("상세 보기").height()>=44,"compact CTA hit target");
      capture(matrix+"-compact");
      if("full".equals(matrix)) {
        handleDrag(true,false,false); await("요약 상태 펼침"); Rect byDrag=settled();
        check(byDrag.height()>compact.height()+20,"upward drag expands the actual sheet");
        await("검증 장부 조회 1 상세 0 쓰기 0"); pass("actual upward MotionEvent expands without full detail");
        handleDrag(false,false,true); await("요약 상태 접힘"); closeTo(settled(),compact,"fast downward flick stops at compact");
        click("상세 보기"); await("요약 상태 펼침"); Rect byButton=settled(); closeTo(byButton,byDrag,"button and drag same sheet bounds");
        evidence.append("BOUNDS compact=").append(compact).append(" drag=").append(byDrag).append(" button=").append(byButton).append('\n');
        await("검증 장부 조회 1 상세 0 쓰기 0"); pass("button/drag equivalent; downward flick retains selection");
        capture("full-expanded");
        Rect photo=bounds("장소 사진 1, 총 3장 중 1번째");
        drag(photo.left+photo.width()*0.8f,photo.centerY(),photo.left+photo.width()*0.2f,photo.centerY(),24,16,false);
        await("장소 사진 2, 총 3장 중 2번째"); await("요약 상태 펼침"); pass("horizontal production gallery swipe keeps expanded state");
        Rect map=bounds("합성 지도 입력 영역");
        drag(map.left+map.width()*0.85f,map.top+32,map.left+map.width()*0.65f,map.top+32,12,16,false);
        check(find("합성 지도 이동 0")==null,"outside input reaches synthetic map"); await("요약 상태 펼침"); pass("outside synthetic map input passes through nonmodal sheet");
        click("전체 상세 보기"); await("전체 상세 테스트 화면"); await("검증 장부 조회 1 상세 1 쓰기 0");
        back(); await("요약 상태 펼침"); closeTo(settled(),byButton,"full detail Back restores expanded summary");
        back(); await("요약 상태 접힘"); back(); await("요약 상태 없음"); pass("real production detail and hardware Back hierarchy");
        click("도토리 핀 1"); await("요약 상태 접힘"); Rect cancelBase=settled();
        handleDrag(true,true,false); await("요약 상태 접힘"); closeTo(settled(),cancelBase,"cancelled up drag restores compact");
        click("상세 보기"); await("요약 상태 펼침"); Rect cancelExpanded=settled();
        handleDrag(false,true,false); await("요약 상태 펼침"); closeTo(settled(),cancelExpanded,"cancelled down drag restores expanded"); pass("ACTION_CANCEL does not commit either snap");
        click("방문 도장 찍기"); await("취소"); click("취소"); await("요약 상태 펼침"); pass("visit confirmation returns to retained summary without mutation");
        click("장소 요약 닫기"); await("요약 상태 없음");
        click("도토리 핀 1"); await("요약 상태 접힘"); settled();
        handleDrag(false,false,true); await("요약 상태 없음"); pass("compact downward dismiss closes selection");
      } else {
        click("상세 보기"); await("요약 상태 펼침"); Rect expanded=settled();
        check(expanded.height()>compact.height(),"geometry variant expands");
        Rect footer=bounds("map-summary-action-footer"), close=bounds("장소 요약 닫기");
        check(footer.height()>0&&close.width()>=44&&close.height()>=44&&close.bottom<=footer.top,"CTA/footer/close remain separate");
        evidence.append("BOUNDS ").append(matrix).append(" compact=").append(compact).append(" expanded=").append(expanded).append(" footer=").append(footer).append(" close=").append(close).append('\n');
        capture(matrix+"-expanded"); click("장소 요약 접기"); await("요약 상태 접힘"); click("장소 요약 닫기"); await("요약 상태 없음");
        pass("small/large-font real bounds, action footer, accessible collapse and close");
      }
      click("긴 내용 전환"); click("도토리 핀 2"); await("요약 상태 접힘"); click("상세 보기"); await("요약 상태 펼침"); settled();
      Rect scroll=bounds("map-summary-scroll"), footerBefore=bounds("map-summary-action-footer");
      boolean reachedEnd=false;
      for(int attempt=0;attempt<10;attempt++) {
        AccessibilityNodeInfo end=find("요약 본문 끝"); Rect endBounds=new Rect();
        if(end!=null) end.getBoundsInScreen(endBounds);
        if(endBounds.height()>0&&endBounds.top>=scroll.top&&endBounds.bottom<=footerBefore.top) { reachedEnd=true; break; }
        check(footerBefore.top>scroll.top+35,"body has a usable scroll viewport");
        drag(scroll.left+30,footerBefore.top-18,scroll.left+30,scroll.top+15,25,16,false);
      }
      check(reachedEnd,"long body last content is reachable above fixed actions");
      await("요약 상태 펼침"); closeTo(bounds("map-summary-action-footer"),footerBefore,"body scroll keeps fixed footer");
      capture(matrix+"-long-scroll"); click("장소 요약 닫기"); await("요약 상태 없음");
      pass("long body scroll and replacement preserve footer and close");
      result.putString("stream",evidence.toString()+"OK ("+passed+" tests)\n"); result.putInt("passed",passed); result.putInt("failed",0); finish(Activity.RESULT_OK,result);
    } catch(Throwable failure) {
      try { capture(matrix+"-failure-before-finish"); describe(ui.getRootInActiveWindow()); } catch(Throwable ignored) {}
      result.putString("stream",evidence.toString()+"FAIL "+failure.getClass().getSimpleName()+": "+failure.getMessage());
      result.putInt("passed",passed); result.putInt("failed",1); finish(Activity.RESULT_CANCELED,result);
    }
  }
}
