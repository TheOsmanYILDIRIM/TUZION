import android.app.Instrumentation;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;

/** Shell-only emulator test: actual two-finger pinch, no app hooks or state writes. */
public final class EditorPinch {
    public static void main(String[] args) {
        float cx=Float.parseFloat(args[0]), cy=Float.parseFloat(args[1]), r=Float.parseFloat(args[2]);
        Instrumentation inst=new Instrumentation();
        long down=SystemClock.uptimeMillis();
        send(inst,down,MotionEvent.ACTION_DOWN,cx,cy,r,1);
        send(inst,down,MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),cx,cy,r,2);
        for(int i=1;i<=20;i++) {
            SystemClock.sleep(28);
            send(inst,down,MotionEvent.ACTION_MOVE,cx,cy,r*(1f+i/20f),2);
        }
        send(inst,down,MotionEvent.ACTION_POINTER_UP | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),cx,cy,r*2,2);
        send(inst,down,MotionEvent.ACTION_UP,cx,cy,r*2,1);
    }
    private static void send(Instrumentation inst,long down,int action,float cx,float cy,float r,int count) {
        MotionEvent.PointerProperties[] props=new MotionEvent.PointerProperties[count];
        MotionEvent.PointerCoords[] coords=new MotionEvent.PointerCoords[count];
        for(int i=0;i<count;i++) {
            props[i]=new MotionEvent.PointerProperties();
            props[i].id=i; props[i].toolType=MotionEvent.TOOL_TYPE_FINGER;
            coords[i]=new MotionEvent.PointerCoords();
            coords[i].x=cx+(i==0?-r:r); coords[i].y=cy;
            coords[i].pressure=1f; coords[i].size=.1f;
        }
        MotionEvent event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,count,
            props,coords,0,0,1f,1f,0,0,InputDevice.SOURCE_TOUCHSCREEN,0);
        try { inst.sendPointerSync(event); } finally { event.recycle(); }
    }
}
