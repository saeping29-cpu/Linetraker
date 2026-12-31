package com.example.linetracker;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;

/** Runtime for the exported ExtraTrees classifier. */
public final class BallForest {
    private static final class Tree {
        final int[] left, right, feature;
        final double[] threshold, probability;
        Tree(int n) {
            left = new int[n]; right = new int[n]; feature = new int[n];
            threshold = new double[n]; probability = new double[n];
        }
        double predict(float[] x) {
            int node = 0;
            while (left[node] != -1) {
                node = x[feature[node]] <= threshold[node] ? left[node] : right[node];
            }
            return probability[node];
        }
    }
    private final Tree[] trees;
    public final int featureCount;
    public BallForest(InputStream input) throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(input))) {
            if (in.readInt() != 0x4c424631) throw new IOException("Invalid forest format");
            int count = in.readInt();
            featureCount = in.readInt();
            if (count < 1 || count > 1000 || (featureCount != 202 && featureCount != 427)) throw new IOException("Invalid forest size");
            trees = new Tree[count];
            for (int k = 0; k < count; k++) {
                int n = in.readInt();
                if (n < 1 || n > 1000000) throw new IOException("Invalid tree size");
                Tree t = new Tree(n);
                for (int j = 0; j < n; j++) {
                    t.left[j] = in.readInt(); t.right[j] = in.readInt(); t.feature[j] = in.readInt();
                    t.threshold[j] = in.readDouble(); t.probability[j] = in.readDouble();
                    if (t.left[j] != -1 && (t.left[j] < 0 || t.left[j] >= n ||
                        t.right[j] < 0 || t.right[j] >= n ||
                        t.feature[j] < 0 || t.feature[j] >= featureCount))
                        throw new IOException("Invalid tree node");
                }
                trees[k] = t;
            }
        }
    }
    public double predict(float[] x) {
        if (x.length != featureCount) throw new IllegalArgumentException("Feature count");
        double sum = 0;
        for (Tree tree : trees) sum += tree.predict(x);
        return sum / trees.length;
    }
}
