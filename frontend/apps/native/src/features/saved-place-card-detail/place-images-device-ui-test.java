package com.pinpop.placeimagesfixture.tests;
import android.app.Activity;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.view.InputDevice;
import android.view.MotionEvent;
import java.io.File;
import java.io.FileOutputStream;

/** Dedicated test APK. It launches and controls only the task's disposable fixture app. */
public final class ImageFixtureInstrumentation extends Instrumentation {
  private UiAutomation ui;
  @Override public void onCreate(Bundle arguments) { super.onCreate(arguments); start(); }
  private AccessibilityNodeInfo find(AccessibilityNodeInfo node, String label) {
    if (node == null) return null;
    if (label.contentEquals(node.getContentDescription()==null?"":node.getContentDescription()) ||
        label.contentEquals(node.getText()==null?"":node.getText())) return node;
    for(int i=0;i<node.getChildCount();i++){AccessibilityNodeInfo found=find(node.getChild(i),label);if(found!=null)return found;}
    return null;
  }
  private AccessibilityNodeInfo find(String label){return find(ui.getRootInActiveWindow(),label);}
  private AccessibilityNodeInfo await(String label){
    long until=SystemClock.uptimeMillis()+15000;
    do {AccessibilityNodeInfo found=find(label);if(found!=null)return found;SystemClock.sleep(100);}while(SystemClock.uptimeMillis()<until);
    throw new AssertionError("Missing accessibility element: "+label);
  }
  private void click(String label){
    AccessibilityNodeInfo node=await(label);
    while(node!=null&&!node.isClickable())node=node.getParent();
    if(node==null||!node.isEnabled()||!node.performAction(AccessibilityNodeInfo.ACTION_CLICK))throw new AssertionError("Cannot activate: "+label);
    SystemClock.sleep(350);
  }
  private void absent(String label){if(find(label)!=null)throw new AssertionError("Unexpected element: "+label);}
  private void swipe(String label, boolean forward){
    Rect bounds=new Rect();await(label).getBoundsInScreen(bounds);
    long down=SystemClock.uptimeMillis();
    float from=bounds.left+bounds.width()*(forward?0.8f:0.2f), to=bounds.left+bounds.width()*(forward?0.2f:0.8f);
    for(int step=0;step<=20;step++){
      int action=step==0?MotionEvent.ACTION_DOWN:step==20?MotionEvent.ACTION_UP:MotionEvent.ACTION_MOVE;
      MotionEvent event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,from+(to-from)*step/20f,bounds.centerY(),0);
      event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
      try{if(!ui.injectInputEvent(event,true))throw new AssertionError("Cannot swipe gallery");}finally{event.recycle();}
      SystemClock.sleep(15);
    }
    SystemClock.sleep(350);
  }
  private void capture(String name)throws Exception{
    Bitmap image=ui.takeScreenshot();if(image==null)throw new AssertionError("Screenshot unavailable");
    try(FileOutputStream stream=new FileOutputStream(new File(getTargetContext().getExternalFilesDir(null),name+".png"))){image.compress(Bitmap.CompressFormat.PNG,100,stream);}
  }
  @Override public void onStart(){
    Bundle result=new Bundle();
    try{
      Intent intent=getTargetContext().getPackageManager().getLaunchIntentForPackage("com.pinpop.placeimagesfixture");
      if(intent==null)throw new AssertionError("Task fixture app missing");
      intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);getTargetContext().startActivity(intent);
      ui=getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
      await("사진 0장");
      for(int count=0;count<=3;count++){
        click("사진 "+count+"장");
        await(count==0?"장소 기본 이미지":"장소 사진 1, 총 "+count+"장 중 1번째");
        absent("다음 장소 사진");absent("이전 장소 사진");
        if(count>1){
          swipe("장소 사진 1, 총 "+count+"장 중 1번째",true);await("장소 사진 2, 총 "+count+"장 중 2번째");
          if(count==3){swipe("장소 사진 2, 총 3장 중 2번째",true);await("장소 사진 3, 총 3장 중 3번째");}
          swipe("장소 사진 "+count+", 총 "+count+"장 중 "+count+"번째",false);await("장소 사진 "+(count-1)+", 총 "+count+"장 중 "+(count-1)+"번째");
        }
        capture("place-images-"+count);click("뒤로");await("목록으로 돌아옴");
      }
      click("사진 로딩 실패");await("장소 기본 이미지");absent("다음 장소 사진");capture("place-images-failure");click("뒤로");await("사진 0장");
      result.putString("stream","PASS: actual Android 0/1/2/3 ordering, swipe, ordinal accessibility, load fallback and production Back.\nOK (1 test)\n");
      result.putInt("passed",1);result.putInt("failed",0);finish(Activity.RESULT_OK,result);
    }catch(Throwable failure){result.putString("stream","FAIL: "+failure.getClass().getSimpleName()+": "+failure.getMessage());result.putInt("passed",0);result.putInt("failed",1);finish(Activity.RESULT_CANCELED,result);}
  }
}
