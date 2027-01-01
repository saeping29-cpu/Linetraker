package com.example.linetracker;
import java.io.*;
import java.util.Base64;
public class NeuralPatchTest {
    public static void main(String[] args)throws Exception{
        var model=new NeuralPatchModel(Base64.getMimeDecoder().wrap(new FileInputStream(args[0])));
        float[][] images=new float[3][2400];
        for(int k=0;k<3;k++)for(int i=0;i<2400;i++)images[k][i]=(i*17+k*23)%256;
        double p=model.predict(images[0],images[1],images[2],40,60,20,30);
        if(Math.abs(p-.2457153438)>1e-4)throw new AssertionError("Python/Java parity "+p);
        if(!Double.isNaN(model.predict(images[0],null,images[2],40,60,20,30)))
            throw new AssertionError("Missing history must fall back");
        try{new NeuralPatchModel(new ByteArrayInputStream(new byte[20]));throw new AssertionError("invalid model");}
        catch(IOException expected){}
        System.out.println("NeuralPatchTest PASS score="+p);
    }
}
