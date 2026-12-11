package mcai.extensions;

public final class FireRingTest {
    public static void main(String[] args) {
        assert FireRingRules.DEFAULT.durationSeconds() == 1500;
        for (int step = 0; step < 150; step++) {
            assert FireRingRules.DEFAULT.radiusAt(step * 10) == 150 - step;
            assert FireRingRules.DEFAULT.radiusAt(step * 10 + 9) == 150 - step;
        }
        assert FireRingRules.DEFAULT.radiusAt(1500) == 0;
        assert FireRingRules.DEFAULT.radiusAt(1600) == 0;
        assert !FireRing.outside(90, -120, 150); // Exactly on the circle is safe.
        assert !FireRing.outside(0, 0, 0);
        assert FireRing.outside(90, -120, 149);
        assert FireRing.outside(120, 120, 150); // Inside the square, outside the circle.
        var custom = new FireRingRules(120, 8);
        assert custom.durationSeconds() == 960 && custom.durationText().equals("16:00");
        assert custom.radiusAt(7) == 120 && custom.radiusAt(8) == 119 && custom.radiusAt(960) == 0;
        try { new FireRingRules(150, 11); throw new AssertionError("duration cap ignored"); }
        catch (IllegalArgumentException expected) { }
        var air = FireRingVisuals.scanAir(-64, 10, y -> y == -63 || y >= -10 && y < -5 || y == 10);
        assert air.cardinality() == 6;
        assert air.get(1) && air.get(54) && air.get(58);
        assert !air.get(0) && !air.get(59) && !air.get(74);
        for (int frame = 0; frame < 17; frame++) {
            int first = FireRingVisuals.distantIndex(0, 3, 17, frame);
            int last = FireRingVisuals.distantIndex(2, 3, 17, frame);
            assert first >= 0 && first < 5;
            assert last >= 11 && last < 17;
        }
        System.out.println("PASS: bedrock-level air, disconnected cave layers, solid blocks and surface excluded; distant sampling stays in budget");
        System.out.println("PASS: all ten-second radius steps, 25:00 deadline, and circular boundary geometry");
    }
}
