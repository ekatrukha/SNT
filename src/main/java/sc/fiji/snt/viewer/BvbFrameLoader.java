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

import bvb.core.BigVolumeBrowser;
import bvvpg.vistools.BvvStackSource;
import ij.ImagePlus;
import sc.fiji.snt.SNT;
import sc.fiji.snt.SNTUI;

import javax.swing.SwingUtilities;

/**
 * Has SNT trace on the frame shown in BVB. SNT searches the pixels of one frame, the one it loaded last, and labels new
 * paths with it, while BVB can show another one. So before a path starts, SNT gets the pixels of BVB's frame (as SNT's
 * BVV viewer does): from SNT's image, or in stream mode from the source BVB shows.
 */
final class BvbFrameLoader {

	private final SNT snt;
	private final Bvb viewer;
	/** Stream mode: the pixels given to SNT last, to give them only once */
	private Object streamed;

	BvbFrameLoader(final SNT snt, final Bvb viewer) {
		this.snt = snt;
		this.viewer = viewer;
	}

	/** @return the frame BVB shows (1-based, as SNT's) */
	static int shownFrame(final BigVolumeBrowser bvb) {
		return bvb.bvvViewer.state().getCurrentTimepoint() + 1;
	}

	/**
	 * Has SNT trace on a frame. Reads pixels: not on the Swing thread. Does nothing if SNT's image is not a time-lapse,
	 * or if SNT is on that frame already.
	 *
	 * @param frame  the frame (1-based)
	 * @param source BVB's source of SNT's tracing channel
	 * @throws IllegalStateException if SNT cannot change its frame now, with the reason (a message for the user)
	 */
	void load(final int frame, final BvvStackSource<?> source) {
		if (!viewer.isTimeLapse()) return;
		final int[] locked = snt.getBatchRetraceChannelFrame();
		if (locked != null && locked[1] != frame)
			throw new IllegalStateException("SNT is re-tracing paths on frame " + locked[1] + ": wait until it finishes");
		if (snt.isStreamMode()) loadFromSource(frame, source);
		else loadFromImage(frame);
	}

	private void loadFromSource(final int frame, final BvvStackSource<?> source) {
		final BigVolumeBrowser bvb = viewer.getBVB();
		if (bvb == null || source == null) throw new IllegalStateException("BVB does not show SNT's tracing channel");
		if (streamed != null && streamed == snt.getLoadedIterable() && snt.getFrame() == frame) return;
		snt.setImageData(bvb.getSourceRAI(source, frame - 1, 0));
		snt.setChannelAndFrame(snt.getChannel(), frame);
		streamed = snt.getLoadedIterable();
	}

	/** as SNT's "Auto-load channel/frame when starting new paths", for the frame of BVB instead of the image window's */
	private void loadFromImage(final int frame) {
		if (snt.getFrame() == frame) return;
		final ImagePlus imp = snt.getImagePlus();
		if (frame > imp.getNFrames()) throw new IllegalStateException("SNT's image has no frame " + frame);
		final SNTUI ui = snt.getUI();
		if (ui != null && ui.isBusy())
			throw new IllegalStateException("SNT is busy: finish what is in progress there to trace on frame " + frame);
		snt.reloadImage(snt.getChannel(), frame);
		if (ui != null) SwingUtilities.invokeLater(ui::ctPositionChanged);
	}
}
