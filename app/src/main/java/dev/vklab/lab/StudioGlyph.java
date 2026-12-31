package dev.vklab.lab;

import android.graphics.*;
import android.graphics.drawable.Drawable;

// Vector icons shared by editor controls, navigation and AI panels.
    final class StudioGlyph extends Drawable {
        final String type;
        final Paint ink=new Paint(Paint.ANTI_ALIAS_FLAG);
        StudioGlyph(String type,int color) {this.type=type; ink.setColor(color);}
        public int getIntrinsicWidth(){return 24;}
        public int getIntrinsicHeight(){return 24;}
        public void draw(Canvas c) {
            c.save();
            c.translate(getBounds().left,getBounds().top);
            c.scale(getBounds().width()/24f,getBounds().height()/24f);
            ink.setStyle(Paint.Style.FILL);
            ink.setStrokeJoin(Paint.Join.ROUND);
            ink.setStrokeCap(Paint.Cap.ROUND);
            ink.setStrokeWidth(2);
            Path p=new Path();
            ink.setStyle(Paint.Style.STROKE);
            ink.setStrokeWidth(1.8f);
            switch(type) {
                case "left","right","down" -> {
                    if(type.equals("left"))c.rotate(180,12,12);
                    if(type.equals("down"))c.rotate(90,12,12);
                    p.moveTo(9,6);p.lineTo(15,12);p.lineTo(9,18);c.drawPath(p,ink);
                }
                case "diff" -> {
                    c.drawLine(6,7,18,7,ink);c.drawLine(12,2,12,12,ink);
                    c.drawLine(6,19,18,19,ink);
                }
                case "stack" -> {
                    c.drawRoundRect(3,3,21,10,2,2,ink);
                    c.drawRoundRect(3,14,21,21,2,2,ink);
                }
                case "gear" -> {
                    for(int i=0;i<24;i++){
                        double angle=i*Math.PI/12;
                        float r=(i%3==0)?8:10;
                        float x=12+r*(float)Math.cos(angle),y=12+r*(float)Math.sin(angle);
                        if(i==0)p.moveTo(x,y);else p.lineTo(x,y);
                    }
                    p.close();c.drawPath(p,ink);c.drawCircle(12,12,3.3f,ink);
                }
                case "speaker","muted" -> {
                    p.moveTo(3,9);p.lineTo(7,9);p.lineTo(12,5);p.lineTo(12,19);
                    p.lineTo(7,15);p.lineTo(3,15);p.close();c.drawPath(p,ink);
                    if(type.equals("speaker")){
                        c.drawArc(9,7,18,17,-48,96,false,ink);
                        c.drawArc(5,3,22,21,-48,96,false,ink);
                    }else{
                        c.drawLine(16,10,21,15,ink);c.drawLine(16,15,21,10,ink);
                    }
                }
                case "mic" -> {
                    c.drawRoundRect(9,2,15,15,3,3,ink);c.drawArc(5,5,19,19,0,180,false,ink);
                    c.drawLine(12,19,12,22,ink);
                }
                case "history" -> {
                    c.drawArc(3,3,21,21,200,299,false,ink);
                    p.moveTo(3,4);p.lineTo(3,10);p.lineTo(9,10);
                    p.moveTo(12,7);p.lineTo(12,12);p.lineTo(15,14);c.drawPath(p,ink);
                }
                case "compose" -> {
                    p.moveTo(12,4);p.lineTo(4,4);p.lineTo(4,20);p.lineTo(20,20);p.lineTo(20,12);
                    p.moveTo(10,14);p.lineTo(11,10);p.lineTo(19,2);p.lineTo(22,5);p.lineTo(14,13);p.close();c.drawPath(p,ink);
                }
                case "send" -> {
                    ink.setStrokeWidth(2.3f);
                    p.moveTo(12,20);p.lineTo(12,4);p.moveTo(5,11);p.lineTo(12,4);p.lineTo(19,11);c.drawPath(p,ink);
                }
                case "check" -> {
                    p.moveTo(4,12);p.lineTo(9,17);p.lineTo(20,6);c.drawPath(p,ink);
                }
                case "shield" -> {
                    p.moveTo(12,2);p.lineTo(21,5);p.lineTo(21,10);p.quadTo(21,18,12,22);
                    p.quadTo(3,18,3,10);p.lineTo(3,5);p.close();
                    p.moveTo(8,12);p.lineTo(11,15);p.lineTo(16,9);c.drawPath(p,ink);
                }
                case "plus" -> {c.drawLine(5,12,19,12,ink);c.drawLine(12,5,12,19,ink);}
                case "pic" -> {
                    c.drawRoundRect(3,4,21,20,2,2,ink);c.drawCircle(8,9,1.5f,ink);
                    p.moveTo(4,18);p.lineTo(10,13);p.lineTo(13,16);p.lineTo(17,11);p.lineTo(21,16);c.drawPath(p,ink);
                }
                case "audio" -> {
                    p.moveTo(8,17);p.lineTo(8,6);p.lineTo(20,3);p.lineTo(20,14);c.drawPath(p,ink);
                    ink.setStyle(Paint.Style.FILL);c.drawOval(2,15,9,21,ink);c.drawOval(14,12,21,18,ink);
                }
                case "headset" -> {
                    p.moveTo(5,5);p.lineTo(19,5);p.quadTo(22,5,22,8);p.lineTo(22,15);p.quadTo(22,18,19,18);
                    p.lineTo(16,18);p.lineTo(13,15);p.lineTo(11,15);p.lineTo(8,18);p.lineTo(5,18);
                    p.quadTo(2,18,2,15);p.lineTo(2,8);p.quadTo(2,5,5,5);c.drawPath(p,ink);
                    c.drawCircle(7,11,1.8f,ink);c.drawCircle(17,11,1.8f,ink);
                }
                case "language" -> {
                    c.drawLine(2,5,14,5,ink);c.drawLine(8,2,8,5,ink);
                    p.moveTo(12,5);p.quadTo(10,13,3,16);p.moveTo(5,9);p.quadTo(7,12,10,14);
                    p.moveTo(12,21);p.lineTo(17,9);p.lineTo(22,21);p.moveTo(14,17);p.lineTo(20,17);c.drawPath(p,ink);
                }
                case "about" -> {
                    c.drawCircle(12,12,9.5f,ink);c.drawLine(12,11,12,17,ink);c.drawPoint(12,7,ink);
                }
                case "update" -> {
                    c.drawLine(12,3,12,15,ink);
                    p.moveTo(7,10);p.lineTo(12,15);p.lineTo(17,10);c.drawPath(p,ink);
                    p.reset();p.moveTo(4,16);p.lineTo(4,20);p.lineTo(20,20);p.lineTo(20,16);c.drawPath(p,ink);
                }
                case "rebuild" -> {
                    c.drawArc(2.5f,2.5f,21.5f,21.5f,-45,302,false,ink);
                    p.moveTo(15,5);p.lineTo(19,5);p.lineTo(19,1);
                    p.moveTo(10,8);p.lineTo(16,12);p.lineTo(10,16);p.close();c.drawPath(p,ink);
                }
                case "branch" -> {
                    c.drawCircle(6,5,2.5f,ink);c.drawCircle(6,19,2.5f,ink);c.drawCircle(18,5,2.5f,ink);
                    c.drawLine(6,7.5f,6,16.5f,ink);p.moveTo(18,7.5f);p.cubicTo(18,15,9,9,6,16);c.drawPath(p,ink);
                }
                case "world" -> {
                    c.drawCircle(12,12,9.5f,ink);c.drawOval(8,2.5f,16,21.5f,ink);c.drawLine(3,12,21,12,ink);
                }
                case "feedback" -> {
                    p.moveTo(6,3);p.lineTo(18,3);p.quadTo(21,3,21,6);p.lineTo(21,14);p.quadTo(21,17,18,17);
                    p.lineTo(11,17);p.lineTo(5,21);p.lineTo(5,17);p.quadTo(2,17,2,14);p.lineTo(2,6);
                    p.quadTo(2,3,6,3);c.drawPath(p,ink);c.drawLine(7,8,16,8,ink);c.drawLine(7,12,13,12,ink);
                }
                case "model" -> {
                    p.moveTo(12,2);p.lineTo(21,7);p.lineTo(21,17);p.lineTo(12,22);p.lineTo(3,17);p.lineTo(3,7);p.close();
                    p.moveTo(3,7);p.lineTo(12,12);p.lineTo(21,7);p.moveTo(12,12);p.lineTo(12,22);c.drawPath(p,ink);
                }
                case "project" -> {
                    p.moveTo(4,5);p.lineTo(9,5);p.lineTo(11.5f,7.5f);p.lineTo(20,7.5f);
                    p.quadTo(22,7.5f,22,10);p.lineTo(22,18);p.quadTo(22,20,20,20);
                    p.lineTo(4,20);p.quadTo(2,20,2,18);p.lineTo(2,7);p.quadTo(2,5,4,5);
                    c.drawPath(p,ink);
                }
                case "samples" -> {
                    for(int x=3;x<=14;x+=11)for(int y=3;y<=14;y+=11)
                        c.drawRoundRect(x,y,x+7,y+7,1.6f,1.6f,ink);
                }
                case "code" -> {
                    p.moveTo(7,7);p.lineTo(2,12);p.lineTo(7,17);
                    p.moveTo(17,7);p.lineTo(22,12);p.lineTo(17,17);
                    p.moveTo(14,4);p.lineTo(10,20);c.drawPath(p,ink);
                }
                case "ai" -> {
                    p.moveTo(10,4);p.quadTo(11,12,18,13);p.quadTo(11,14,10,22);
                    p.quadTo(9,14,2,13);p.quadTo(9,12,10,4);c.drawPath(p,ink);
                    c.drawLine(19,2,19,8,ink);c.drawLine(16,5,22,5,ink);
                }
                case "share" -> {
                    c.drawCircle(5,12,3,ink);c.drawCircle(18,5,3,ink);c.drawCircle(18,19,3,ink);
                    c.drawLine(7.7f,10.6f,15.3f,6.4f,ink);c.drawLine(7.7f,13.4f,15.3f,17.6f,ink);
                }
                case "run" -> {ink.setStyle(Paint.Style.FILL);p.moveTo(5,3);p.lineTo(21,12);p.lineTo(5,21);p.close();c.drawPath(p,ink);}
                case "pause" -> {
                    ink.setStyle(Paint.Style.FILL);
                    c.drawRoundRect(5,4,10,20,1,1,ink);c.drawRoundRect(14,4,19,20,1,1,ink);
                }
                case "stop" -> {ink.setStyle(Paint.Style.FILL);c.drawRoundRect(5,5,19,19,3,3,ink);}
                case "more" -> {ink.setStyle(Paint.Style.FILL);for(int i=5;i<21;i+=7)c.drawCircle(12,i,1.9f,ink);}
                case "search" -> {
                    c.drawCircle(10,10,6.5f,ink);
                    c.drawLine(15,15,21,21,ink);
                }
                case "terminal" -> {
                    c.drawRoundRect(2,4,22,20,2.5f,2.5f,ink);
                    p.moveTo(6,9);p.lineTo(9,12);p.lineTo(6,15);c.drawPath(p,ink);
                    c.drawLine(12,15,17,15,ink);
                }
                case "undo","redo" -> {
                    if(type.equals("redo"))c.scale(-1,1,12,12);
                    ink.setStyle(Paint.Style.STROKE);
                    p.moveTo(8,4);p.lineTo(3,9);p.lineTo(8,14);
                    p.moveTo(4,9);p.lineTo(14,9);p.cubicTo(23,9,23,20,15,20);p.lineTo(10,20);
                    c.drawPath(p,ink);
                }
                case "copy" -> {
                    c.drawRoundRect(8,8,21,21,2,2,ink);
                    p.moveTo(5,16);p.quadTo(3,16,3,14);p.lineTo(3,5);p.quadTo(3,3,5,3);
                    p.lineTo(14,3);p.quadTo(16,3,16,5);c.drawPath(p,ink);
                }
                case "discard" -> {
                    c.drawLine(3,6,21,6,ink);c.drawLine(9,3,15,3,ink);
                    p.moveTo(5,6);p.lineTo(6,21);p.lineTo(18,21);p.lineTo(19,6);c.drawPath(p,ink);
                    c.drawLine(10,10,10,17,ink);c.drawLine(14,10,14,17,ink);
                }
                case "save" -> {
                    ink.setStyle(Paint.Style.STROKE);
                    p.moveTo(4,3);p.lineTo(16,3);p.lineTo(21,8);p.lineTo(21,21);p.lineTo(3,21);p.lineTo(3,3);p.close();
                    p.moveTo(8,4);p.lineTo(8,9);p.lineTo(16,9);p.lineTo(16,4);
                    p.moveTo(8,21);p.lineTo(8,14);p.lineTo(16,14);p.lineTo(16,21);
                    c.drawPath(p,ink);
                }
            }
            c.restore();
        }
        public void setAlpha(int alpha){ink.setAlpha(alpha);}
        public void setColorFilter(ColorFilter filter){ink.setColorFilter(filter);}
        public int getOpacity(){return PixelFormat.TRANSLUCENT;}
    }
