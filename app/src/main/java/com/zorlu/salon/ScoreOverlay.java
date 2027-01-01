package com.zorlu.salon;

import android.content.SharedPreferences;
import android.view.*;
import android.widget.*;

final class ScoreOverlay extends FrameLayout {
    private final SalonActivity host;
    private final SharedPreferences prefs;
    private final View panel;
    private final int slop,step;
    private float x,y;
    private boolean moving,dragging,moved;
    private View previous;
    private boolean onPanel;
    private final boolean playback;
    private final int preferredWidth;
    private final android.graphics.Rect focusedRect=new android.graphics.Rect();
    private final android.graphics.Rect panelRect=new android.graphics.Rect();
    private MotionEvent finger;
    private KeyEvent pending;
    private final int timeout=ViewConfiguration.getLongPressTimeout();

    ScoreOverlay(SalonActivity host,SharedPreferences prefs,View panel,int width,int height,boolean playback){
        super(host);
        this.host=host;
        this.prefs=prefs;
        this.panel=panel;
        this.playback=playback;
        preferredWidth=width;
        panel.setFocusable(true);
        panel.setContentDescription("İddaa · Taşımak için OK tuşunu basılı tut");
        panel.setOnFocusChangeListener((v,active)->{
            onPanel=active;
            panel.setSelected(active);
        });
        slop=ViewConfiguration.get(host).getScaledTouchSlop();
        step=Math.max(1,height/6);
        addView(panel,new LayoutParams(width,height,Gravity.TOP|Gravity.LEFT));
        addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->restore());
    }
    @Override protected void onMeasure(int width,int height){
        panel.getLayoutParams().width=Math.min(preferredWidth,MeasureSpec.getSize(width));
        super.onMeasure(width,height);
    }
    @Override protected void onLayout(boolean changed,int l,int t,int r,int b){
        super.onLayout(changed,l,t,r,b);
        if(!moving&&!dragging)restore();
    }
    void avoid(View old,View focused){
        if(focused==panel&&old!=null)previous=old;
        if(playback||moving||dragging||onPanel||focused==null||focused==panel||getHeight()==0)return;
        restore();
        if(panel.getGlobalVisibleRect(panelRect)&&focused.getGlobalVisibleRect(focusedRect)&&android.graphics.Rect.intersects(panelRect,focusedRect)){
            place(panel.getX(),focusedRect.centerY()>getHeight()/2?0:rangeY());
        }
    }
    private int rangeX(){return Math.max(0,getWidth()-panel.getWidth());}
    private int rangeY(){return Math.max(0,getHeight()-panel.getHeight()-(!playback&&"phone".equals(prefs.getString("deviceMode","tv"))?Math.round(68*getResources().getDisplayMetrics().density):0));}
    private void restore(){
        place(rangeX()*prefs.getFloat("scoreX",1f),rangeY()*prefs.getFloat("scoreY",playback?0.8f:1f));
    }
    private void place(float left,float top){
        panel.setX(Math.max(0,Math.min(rangeX(),left)));
        int minY=playback?Math.min(rangeY(),host.scoreTop()):Math.min(rangeY(),Math.round(90*getResources().getDisplayMetrics().density));
        panel.setY(Math.max(minY,Math.min(rangeY(),top)));
    }
    private void finish(){
        SharedPreferences.Editor edit=prefs.edit();
        if(rangeX()>0)edit.putFloat("scoreX",panel.getX()/rangeX());
        if(rangeY()>0)edit.putFloat("scoreY",panel.getY()/rangeY());
        edit.apply();
        reset();
    }
    private void clearFinger(){
        removeCallbacks(touchHold);
        if(finger!=null)finger.recycle();
        finger=null;
    }
    void reset(){
        removeCallbacks(keyHold);
        pending=null;
        clearFinger();
        if(moving){
            panel.getBackground().clearColorFilter();
            restore();
        }
        moving=dragging=moved=false;
    }
    @Override protected void onDetachedFromWindow(){reset();super.onDetachedFromWindow();}
    private void begin(){
        moving=true;
        panel.getBackground().mutate().setColorFilter(0xff805200,android.graphics.PorterDuff.Mode.SRC_ATOP);
    }
    private final Runnable keyHold=()->{
        begin();
        Toast.makeText(getContext(),"Yönlerle taşı • OK bırak • Geri iptal",Toast.LENGTH_SHORT).show();
    };
    boolean key(KeyEvent e){
        int code=e.getKeyCode();
        boolean ok=code==KeyEvent.KEYCODE_DPAD_CENTER||code==KeyEvent.KEYCODE_ENTER||code==KeyEvent.KEYCODE_NUMPAD_ENTER;
        boolean down=e.getAction()==KeyEvent.ACTION_DOWN;
        if(dragging)return false;
        if(ok&&pending!=null){
            if(!down){
                removeCallbacks(keyHold);

                pending=null;
                if(e.isCanceled())reset();
                else if(!moving){Toast.makeText(host,"Taşımak için OK tuşunu basılı tut",Toast.LENGTH_SHORT).show();}
                else if(moved)finish();
            }
            return true;
        }
        if(!moving){
            if(down&&code==KeyEvent.KEYCODE_DPAD_UP&&!onPanel&&e.getRepeatCount()==0){
                View current=host.getCurrentFocus();
                if(current!=null&&current.focusSearch(View.FOCUS_UP)==null){
                    previous=current;
                    return panel.requestFocus();
                }
            }
            if(onPanel&&(code==KeyEvent.KEYCODE_BACK||code==KeyEvent.KEYCODE_DPAD_DOWN)){
                if(!down){
                    if(previous==null||!previous.requestFocus())panel.clearFocus();
                }
                return true;
            }
            if(!onPanel||!ok||!down||e.getRepeatCount()!=0)return false;
            pending=new KeyEvent(e);
            postDelayed(keyHold,timeout);
            return true;
        }
        if(ok||code==KeyEvent.KEYCODE_BACK){
            if(!down){if(ok)finish();else reset();}
            return true;
        }
        if(code<KeyEvent.KEYCODE_DPAD_UP||code>KeyEvent.KEYCODE_DPAD_RIGHT)return false;
        if(down){
            int d=step*(e.getRepeatCount()>6?3:1);
            int dx=code==KeyEvent.KEYCODE_DPAD_LEFT?-d:code==KeyEvent.KEYCODE_DPAD_RIGHT?d:0;
            int dy=code==KeyEvent.KEYCODE_DPAD_UP?-d:code==KeyEvent.KEYCODE_DPAD_DOWN?d:0;
            place(panel.getX()+dx,panel.getY()+dy);
            moved=true;
        }
        return true;
    }
    private final Runnable touchHold=this::startDrag;
    private void startDrag(){
        if(finger==null)return;
        finger.setAction(MotionEvent.ACTION_CANCEL);
        host.cancelScoreTouch(finger);
        clearFinger();
        begin();
        dragging=true;
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
    }
    boolean touch(MotionEvent e){
        int action=e.getActionMasked();
        if(dragging){
            if(action==MotionEvent.ACTION_MOVE||action==MotionEvent.ACTION_UP){
                place(panel.getX()+e.getRawX()-x,panel.getY()+e.getRawY()-y);
                x=e.getRawX();y=e.getRawY();
                if(action==MotionEvent.ACTION_UP)finish();
            }else if(action==MotionEvent.ACTION_CANCEL||action==MotionEvent.ACTION_POINTER_DOWN)reset();
            return true;
        }
        if(moving||pending!=null)return false;
        if(action==MotionEvent.ACTION_DOWN){
            clearFinger();
            int[] pos=new int[2];
            panel.getLocationOnScreen(pos);
            x=e.getRawX();y=e.getRawY();
            if(x>=pos[0]&&x<pos[0]+panel.getWidth()&&y>=pos[1]&&y<pos[1]+panel.getHeight()){
                finger=MotionEvent.obtain(e);
                postDelayed(touchHold,timeout);
            }
        }else if(finger!=null&&(action!=MotionEvent.ACTION_MOVE||Math.hypot(e.getRawX()-x,e.getRawY()-y)>slop))clearFinger();
        return false;
    }
}
