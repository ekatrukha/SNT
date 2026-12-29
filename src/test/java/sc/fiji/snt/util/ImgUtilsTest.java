/*-
 * #%L
 * Fiji distribution of ImageJ for the life sciences.
 * %%
 * Copyright (C) 2010 - 2026 Fiji developers.
 * %%
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public
 * License along with this program.  If not, see
 * <http://www.gnu.org/licenses/gpl-3.0.html>.
 * #L%
 */


package sc.fiji.snt.util;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

import ij.ImagePlus;
import ij.ImageStack;
import ij.process.ShortProcessor;
import net.imglib2.RandomAccess;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.type.numeric.integer.UnsignedShortType;

/** Tests for {@link ImgUtils} */
public class ImgUtilsTest {

	static {
		net.imagej.patcher.LegacyInjector.preinit();
	}

	private static final int W = 3, H = 2;

	/** each combination of single and multiple channels, slices and frames, all of different sizes */
	@Test
	public void ctSlice3dIsTheVolumeOfItsChannelAndFrame() {
		for (final int nC : new int[] { 1, 2 })
			for (final int nZ : new int[] { 1, 4 })
				for (final int nT : new int[] { 1, 5 })
					checkSlices(image(nC, nZ, nT));
	}

	private static void checkSlices(final ImagePlus imp) {
		for (int c = 1; c <= imp.getNChannels(); c++) {
			for (int t = 1; t <= imp.getNFrames(); t++) {
				final String what = imp.getTitle() + ", channel " + c + ", frame " + t;
				final RandomAccessibleInterval<UnsignedShortType> volume = ImgUtils.getCtSlice3d(imp, c, t);
				assertArrayEquals(what, new long[] { W, H, imp.getNSlices() }, volume.dimensionsAsLongArray());
				final RandomAccess<UnsignedShortType> ra = volume.randomAccess();
				for (int z = 0; z < imp.getNSlices(); z++)
					for (int y = 0; y < H; y++)
						for (int x = 0; x < W; x++)
							assertEquals(what, value(x, y, c, z + 1, t), ra.setPositionAndGet(x, y, z).get());
			}
		}
	}

	/** an image in which each pixel has its own value */
	private static ImagePlus image(final int nC, final int nZ, final int nT) {
		final ImageStack stack = new ImageStack(W, H);
		for (int t = 1; t <= nT; t++)
			for (int z = 1; z <= nZ; z++)
				for (int c = 1; c <= nC; c++) {
					final ShortProcessor ip = new ShortProcessor(W, H);
					for (int y = 0; y < H; y++)
						for (int x = 0; x < W; x++) ip.set(x, y, value(x, y, c, z, t));
					stack.addSlice(ip);
				}
		final ImagePlus imp = new ImagePlus("C" + nC + " Z" + nZ + " T" + nT, stack);
		imp.setDimensions(nC, nZ, nT);
		return imp;
	}

	private static int value(final int x, final int y, final int c, final int z, final int t) {
		return x + 10 * y + 100 * c + 1000 * z + 10000 * (t - 1);
	}
}
