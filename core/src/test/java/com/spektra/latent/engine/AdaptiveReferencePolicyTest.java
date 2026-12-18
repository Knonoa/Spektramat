package com.spektra.latent.engine;

import kotlin.Pair;
import org.junit.Test;

import static org.junit.Assert.*;

/** Exercise the engine's internal numeric policies on the host, without Bitmap or JNI. */
public class AdaptiveReferencePolicyTest {
    private static final MatchPolicy policy = MatchPolicy.INSTANCE;

    private interface Node {
        float[] at(float r, float g, float b);
    }

    private static float[] lut(Node fn) {
        float[] result = new float[14739];
        int i = 0;
        for (int b = 0; b <= 16; b++) for (int g = 0; g <= 16; g++) for (int r = 0; r <= 16; r++) {
            for (float c : fn.at(r/16f, g/16f, b/16f)) result[i++] = c;
        }
        return result;
    }

    private static float[] identity() { return lut((r,g,b) -> new float[]{r,g,b}); }

    private static ReferenceLutPair pair(float[] first, float[] second) {
        return ReferenceLutPair.Companion.from(new Pair<>(first, second));
    }

    @Test public void redFastInterleavedRgbAndBothStagesAreTrilinearInCodeSpace() {
        float[] first = lut((r,g,b) -> new float[]{b*g, 1-r, r*g*b});
        float[] second = lut((r,g,b) -> new float[]{g*b, r, r*g*b});
        float[] before = first.clone(), after = second.clone();
        float[] input = { .871f,.461f,.237f, 1,0,1, 0,1,1, 1,1,1, .31f,.23f,.96f };
        ReferenceLutPair tables = pair(first, second);
        double[] actual = tables.predict(input);
        for (int i = 0; i < input.length; i += 3) {
            double r = input[i], g = input[i+1], b = input[i+2];
            assertEquals((1-r)*r*g*b, policy.encode(actual[i]), 1e-7);
            assertEquals(b*g, policy.encode(actual[i+1]), 1e-7);
            assertEquals(b*g*(1-r)*r*g*b, policy.encode(actual[i+2]), 1e-7);
        }
        assertArrayEquals(actual, tables.predict(input), 0);
        assertArrayEquals(before, first, 0);
        assertArrayEquals(after, second, 0);
    }

    @Test public void clampCoordinatesAndFinalCodesButNeverIndividualVertices() {
        // At half a cell, (-.5, 1) mixes to .25 and (1.5, 0) to .75, not .5.
        float[] wide = lut((r,g,b) -> new float[]{r == 0 ? -.5f : 1, g == 0 ? 1.5f : 0, b});
        float[] input = {1/32f,1/32f,.25f, 0,0,1};
        double[] expected = {policy.decode(.25), policy.decode(.75), policy.decode(.25), 0,1,1};
        assertArrayEquals(expected, pair(wide, identity()).predict(input), 1e-12);
        assertArrayEquals(expected, pair(identity(), wide).predict(input), 1e-12);
        // The second LUT need not be the identity at the border.
        float[] rotate = lut((r,g,b) -> new float[]{g,b,r});
        assertArrayEquals(new double[]{1,1,0}, pair(wide, rotate).predict(new float[]{0,0,1}), 0);
    }

    @Test public void invalidTablesAreOptional() {
        assertNull(pair(identity(), new float[14738]));
        float[] bad = identity();
        bad[14738] = Float.NaN;
        assertNull(pair(bad, identity()));
        bad[14738] = Float.POSITIVE_INFINITY;
        assertNull(pair(identity(), bad));
    }

    @Test public void lockingAndProtectionKeepEachNodeInGamutAtItsLinearY() {
        float[] grid = StockLab.INSTANCE.grid(33);
        double[] base = new double[grid.length];
        for (int i = 0; i < grid.length; i++) base[i] = policy.decode(grid[i]);
        double[] graded = pair(identity(), lut((r,g,b) -> new float[]{1-g, b*.03f, 1-r})).predict(grid);
        NearSkinProtection skin = new NearSkinProtection(new int[]{0xffc88c70});
        policy.finish(base, grid, graded, true, skin);
        for (int i = 0; i < grid.length; i += 3) {
            assertEquals(policy.luma(base,i), policy.luma(graded,i), 1e-12);
            for (int c = 0; c < 3; c++) assertTrue(graded[i+c] >= 0 && graded[i+c] <= 1);
        }
    }

    @Test public void swatchesEmphasizeTheirOwnColoursAndRejectAchromaticOrExtremeInputs() {
        NearSkinProtection generic = new NearSkinProtection(new int[0]);
        NearSkinProtection invalid = new NearSkinProtection(new int[]{0, -1, 0xff777777, 0xffff0000, 0xff0088ff});
        NearSkinProtection one = new NearSkinProtection(new int[]{0xffc88c70});
        NearSkinProtection both = new NearSkinProtection(new int[]{0xffc88c70, 0xff683c2c});
        double r = 200/255., g = 140/255., b = 112/255.;
        assertEquals(generic.weight(r,g,b), invalid.weight(r,g,b), 0);
        assertTrue(generic.weight(r,g,b) > .5);
        assertTrue(one.weight(r,g,b) > generic.weight(r,g,b));
        assertEquals(one.weight(r,g,b), both.weight(r,g,b), 0);
        r = 104/255.; g = 60/255.; b = 44/255.;
        assertTrue(one.weight(r,g,b) < generic.weight(r,g,b));
        assertTrue(both.weight(r,g,b) > generic.weight(r,g,b));
        for (NearSkinProtection guard : new NearSkinProtection[]{generic, one, both}) {
            assertEquals(0, guard.weight(.4,.4,.4), 0);
            assertEquals(0, guard.weight(.2,.5,.7), 0);
            assertEquals(0, guard.weight(1,.4,0), 0);
        }
    }

    @Test public void suggestedPercentRespondsToMeasuredMovementAndTonalSupport() {
        double move = policy.movement(new float[]{0,0,0}, new double[]{1,1,1});
        assertEquals(255, move, 1e-9);
        float moderate = policy.strength(8,.5,.3f);
        assertEquals(60, moderate, 0);
        assertTrue(policy.strength(2,.5,.3f) > moderate);
        assertTrue(policy.strength(8,.1,.3f) < moderate);
        assertTrue(policy.strength(8,.5,.9f) < moderate);
        assertTrue(policy.strength(move,.5,.3f) < moderate);
        assertTrue(policy.strength(move,0,1) >= 0 && policy.strength(0,1,0) <= 100);
    }
}
