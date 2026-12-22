package dev.vklab.lab;

import java.util.*;
import java.util.concurrent.CancellationException;

/** Half-open, zero-based line ranges. Keep newlines in the comparison, including at EOF. */
final class LineDiff {
    record Change(int oldStart,int oldEnd,int newStart,int newEnd){}
    final Lines before,after;
    final List<Change> edits=new ArrayList<>();
    int added,removed;
    boolean coarse;

    static final class Lines {
        final String text;
        final int[] offsets;
        Lines(String text){
            this.text=text;
            int count=0;
            for(int i=0;i<text.length();i++){
                if(text.charAt(i)=='\n'||i==text.length()-1)count++;
                if(count>250000)throw new IllegalArgumentException("行数超过 25 万，请在编辑器查看");
            }
            offsets=new int[count+1];
            for(int i=0,j=1;i<text.length();i++)if(text.charAt(i)=='\n')offsets[j++]=i+1;
            offsets[count]=text.length();
        }
        int size(){return offsets.length-1;}
        int length(int i){return offsets[i+1]-offsets[i];}
        boolean same(int i,Lines other,int j){
            return length(i)==other.length(j)&&text.regionMatches(offsets[i],other.text,other.offsets[j],length(i));
        }
        String display(int i,boolean changed){
            int from=offsets[i],to=offsets[i+1];
            boolean newline=text.charAt(to-1)=='\n';
            if(newline)to--;
            if(to-from>2000){
                int end=from+2000;
                if(Character.isHighSurrogate(text.charAt(end-1)))end--;
                return text.substring(from,end)+" … [长行已截短]";
            }
            String line=text.substring(from,to).replace("\r","␍");
            return changed&&!newline?line+"  [无行尾换行]":line;
        }
    }

    LineDiff(String original,String current){
        before=new Lines(original);
        after=new Lines(current);
        int start=0,a=before.size(),b=after.size();
        while(start<a&&start<b&&before.same(start,after,start))start++;
        while(a>start&&b>start&&before.same(a-1,after,b-1)){a--;b--;}
        if(a==start&&b==start)return;
        if(a==start||b==start||!align(start,a-start,b-start)){
            coarse=a!=start&&b!=start;
            edits.add(new Change(start,a,start,b));
        }
        for(Change e:edits){removed+=e.oldEnd-e.oldStart;added+=e.newEnd-e.newStart;}
    }

    // Bounded Myers search. Each row stores x for diagonals -d,-d+2,...,d.
    // A rewrite beyond the budget is shown as one block, without omitting changed lines.
    private boolean align(int start,int n,int m){
        int limit=Math.min(n+m,512);
        if(Math.abs(n-m)>limit)return false;
        int[][] trace=new int[limit+1][];
        long budget=32L*1024*1024;
        for(int d=0;d<=limit;d++){
            if(Thread.currentThread().isInterrupted())throw new CancellationException();
            int[] row=trace[d]=new int[d+1];
            for(int i=0;i<=d;i++){
                int x=d==0?0:advance(trace[d-1],i);
                int y=x-(2*i-d);
                while(x<n&&y<m){
                    budget-=1+before.length(start+x);
                    if(budget<0)return false;
                    if(!before.same(start+x,after,start+y))break;
                    x++;y++;
                }
                row[i]=x;
                if(x>=n&&y>=m){
                    backtrack(trace,d,i,start,n,m);
                    return true;
                }
            }
        }
        return false;
    }
    private static boolean insertion(int[] prev,int i){
        return i==0||i<prev.length&&prev[i-1]<prev[i];
    }
    private static int advance(int[] prev,int i){
        return insertion(prev,i)?prev[i]:prev[i-1]+1;
    }
    private void backtrack(int[][] trace,int d,int i,int start,int x,int y){
        int endX=x,endY=y;
        while(d>0){
            int[] prev=trace[d-1];
            int stepX=advance(prev,i),stepY=stepX-(2*i-d);
            if(x!=stepX){
                if(x!=endX||y!=endY)edits.add(new Change(start+x,start+endX,start+y,start+endY));
                endX=stepX;endY=stepY;
            }
            if(!insertion(prev,i))i--;
            d--;
            x=prev[i];y=x-(2*i-d);
        }
        edits.add(new Change(start+x,start+endX,start+y,start+endY));
        Collections.reverse(edits);
    }
}
