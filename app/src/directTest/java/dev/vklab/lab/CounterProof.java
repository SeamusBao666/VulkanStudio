package dev.vklab.lab;

import android.graphics.Bitmap;
import android.graphics.Color;

/** Check only the private display output against the fixed regions of the counter. */
final class CounterProof {
    static final int BEFORE=1, AFTER=2;
    static final int INK=0xff101b32, BLUE=0xff2257ce, GREEN=0xff08765e;
    static final int GOLD=0xffffca54, MINT=0xff61f1d2, WHITE=0xfff5fbff, GRAY=0xff445678;
    private static final int[] ZERO={14,17,17,17,17,17,14}, ONE={4,12,4,4,4,4,14};

    private static boolean near(int c,int target) {
        return Color.alpha(c)>245 && Math.abs(Color.red(c)-Color.red(target))<=22
                && Math.abs(Color.green(c)-Color.green(target))<=22
                && Math.abs(Color.blue(c)-Color.blue(target))<=22;
    }

    interface Pixel { int at(int x,int y); }

    // The unmodified target draws its own score. Check all 70 digit cells, both rails,
    // the 5-step indicator, the background and the actual center before accepting an image.
    private static boolean score(Pixel in,int phase) {
        if (phase!=BEFORE && phase!=AFTER) return false;
        int face=phase==BEFORE ? BLUE : GREEN;
        if (!near(in.at(360,240),face) || !near(in.at(32,32),INK)
                || !near(in.at(60,72),INK)) return false;
        for (int y : new int[]{120,240,360}) {
            if (!near(in.at(90,y),MINT) || !near(in.at(630,y),GOLD)
                    || !near(in.at(140,y),face) || !near(in.at(580,y),face)
                    || !near(in.at(675,y),INK)) return false;
        }
        for (int i=0;i<5;++i) {
            int badge=(i==phase-1) ? GOLD : (i==4 ? MINT : GRAY);
            if (!near(in.at(276+42*i,430),badge)) return false;
        }
        for (int digit=0;digit<2;++digit) {
            int[] mask=(digit==1 && phase==AFTER) ? ONE : ZERO;
            for (int row=0;row<7;++row) for (int col=0;col<5;++col) {
                int want=(mask[row]&(16>>col))!=0 ? WHITE : face;
                if (!near(in.at(230+digit*156+26*col,162+26*row),want)) return false;
            }
        }
        return true;
    }

    static boolean matches(Bitmap b,int phase) {
        return b!=null && b.getWidth()==720 && b.getHeight()==480 && score(b::getPixel,phase);
    }
}
