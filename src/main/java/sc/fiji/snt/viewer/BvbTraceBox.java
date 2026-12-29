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

package sc.fiji.snt.viewer;

import java.util.LinkedHashMap;
import java.util.Map;

import net.imglib2.FinalRealInterval;
import net.imglib2.RealInterval;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.util.Intervals;

import bvb.picking.ClipRegion;
import bvb.utils.Misc;
import bvvpg.source.converters.GammaConverterSetup;
import bvvpg.vistools.BvvStackSource;
import sc.fiji.snt.SNT;
import sc.fiji.snt.util.PointInImage;

/**
 * The trace box: while a path is in progress, SNT's image in BVB is clipped to a box around the path's last node, so
 * that dense data in front of and behind it is out of the way (as in BigTrace). Clicks land only inside the box, as
 * BVB's picking respects clipping. Paths are not clipped. Clipping set by the user comes back when the path is finished
 * or discarded. On or off, and the size: {@link BvbSettings}. All methods run on the EDT.
 */
class BvbTraceBox {

	private final SNT snt;
	private final Bvb viewer;
	/** the channels clipped now, with what to restore */
	private final Map<GammaConverterSetup, Clipped> clipped = new LinkedHashMap<>();

	BvbTraceBox(final SNT snt, final Bvb viewer) {
		this.snt = snt;
		this.viewer = viewer;
	}

	/**
	 * Moves the box to a point, or takes it away.
	 *
	 * @param center the last node of the path in progress, or null without one
	 */
	void show(final PointInImage center) {
		if (center == null || !viewer.getSettings().isTraceBox()) {
			hide();
			return;
		}
		final RealInterval box = region(snt, center, viewer.getSettings().getTraceRegionSize());
		for (final BvvStackSource<?> channel : viewer.getImageSources())
			if (channel.getConverterSetups().getFirst() instanceof GammaConverterSetup setup)
				clipped.computeIfAbsent(setup, s -> new Clipped(s, channel)).clipTo(box);
	}

	private void hide() {
		clipped.values().forEach(Clipped::restore);
		clipped.clear();
	}

	/** forgets the clipped channels (BVB was closed) */
	void reset() {
		clipped.clear();
	}

	/**
	 * The trace region around a point: as many voxels along each axis, so a longer box along Z for the usual voxels.
	 * It can reach beyond the image.
	 */
	static RealInterval region(final SNT snt, final PointInImage p, final int voxels) {
		final double half = voxels / 2.0;
		final double x = half * snt.getPixelWidth(), y = half * snt.getPixelHeight(), z = half * snt.getPixelDepth();
		return FinalRealInterval.createMinMax(p.x - x, p.y - y, p.z - z, p.x + x, p.y + y, p.z + z);
	}

	/** a channel clipped to the box, and its clipping before that */
	private static class Clipped {

		private final GammaConverterSetup setup;
		private final RealInterval volume;
		private final int stateBefore;
		private final RealInterval intervalBefore;
		private final AffineTransform3D transformBefore = new AffineTransform3D();
		private RealInterval box;

		Clipped(final GammaConverterSetup setup, final BvvStackSource<?> channel) {
			this.setup = setup;
			volume = Misc.getSourceBoundingBoxAllTP(channel.getSources().getFirst().getSpimSource());
			stateBefore = setup.getClipState();
			// not clipped so far: BVB takes the whole volume then, and cannot go back to "none"
			intervalBefore = (setup.getClipInterval() == null) ? volume : new FinalRealInterval(setup.getClipInterval());
			setup.getClipTransform(transformBefore);
		}

		void clipTo(final RealInterval around) {
			// not beyond the volume, or the ranges of BVB's Clipping card would grow
			final RealInterval inVolume = Intervals.intersect(around, volume);
			if (Intervals.isEmpty(inVolume)) return;
			box = new FinalRealInterval(inVolume);
			setup.setClipInterval(box);
			setup.setClipTransform(new AffineTransform3D());
			setup.setClipState(ClipRegion.SHOW_INSIDE);
		}

		void restore() {
			// changed in BVB's Clipping card meanwhile: that is what the user wants now
			if (box == null || setup.getClipState() != ClipRegion.SHOW_INSIDE || !Intervals.equals(box, setup.getClipInterval()))
				return;
			setup.setClipState(stateBefore);
			setup.setClipInterval(intervalBefore);
			setup.setClipTransform(transformBefore);
		}
	}
}
