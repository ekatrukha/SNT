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

import java.awt.Component;
import java.awt.Point;
import java.awt.event.ActionListener;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.Collection;
import java.util.Collections;

import javax.swing.JCheckBoxMenuItem;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.KeyStroke;
import javax.swing.MenuElement;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;

import bvb.core.BigVolumeBrowser;
import bvb.picking.SkeletonPick;
import bvb.picking.VolumePick;
import sc.fiji.snt.Path;
import sc.fiji.snt.PathAndFillManager;
import sc.fiji.snt.SNT;
import sc.fiji.snt.SNTUI;
import sc.fiji.snt.gui.ContextMenuCommand;
import sc.fiji.snt.gui.IconFactory;
import sc.fiji.snt.gui.NodeEditCommand;

/**
 * The right-click menu of BVB's canvas when BVB is opened from SNT: the items of SNT's BVV viewer menu
 * ({@code BigViewerMenu}) that BVB can do, with the same labels, icons and keys. A right click without moving
 * opens it; a right drag still pans BVB's view. The menu acts at the point it was opened at.
 */
class BvbMenu {

	/** a right click that moved less than this (pixels) between press and release, not a drag (pan) */
	private static final int CLICK_TOLERANCE_PX = 4;

	private final SNT snt;
	private final BvbTracer tracer;
	private Point rightPress;

	private final MouseAdapter listener = new MouseAdapter() {
		@Override
		public void mousePressed(final MouseEvent e) {
			rightPress = SwingUtilities.isRightMouseButton(e) ? e.getPoint() : null;
		}

		@Override
		public void mouseReleased(final MouseEvent e) {
			final Point start = rightPress;
			rightPress = null;
			if (start == null || !SwingUtilities.isRightMouseButton(e)) return;
			if (start.distance(e.getPoint()) > CLICK_TOLERANCE_PX) return; // a drag: BVB pans
			show((Component) e.getSource(), e.getPoint());
		}
	};

	BvbMenu(final SNT snt, final BvbTracer tracer) {
		this.snt = snt;
		this.tracer = tracer;
	}

	void install(final Component canvas) {
		canvas.addMouseListener(listener);
	}

	void uninstall(final Component canvas) {
		canvas.removeMouseListener(listener);
	}

	/** builds the menu for the current state and shows it at a canvas point */
	JPopupMenu show(final Component canvas, final Point at) {
		final JPopupMenu menu = build(at);
		menu.show(canvas, at.x, at.y);
		return menu;
	}

	// ---- the menu ----

	JPopupMenu build(final Point at) {
		final SNTUI ui = snt.getUI();
		final boolean sntPaused = ui != null && ui.getState() == SNTUI.SNT_PAUSED;
		final boolean hasPaths = snt.getPathAndFillManager().size() > 0;
		final boolean hasSelection = ui != null && !snt.getSelectedPaths().isEmpty();
		final boolean inProgress = tracer.isPathInProgress();
		final boolean canStart = tracer.isTracing() && !inProgress && !tracer.isComputing() && !tracer.isSntBusy();
		final Path single = snt.getSingleSelectedPath();

		final JPopupMenu menu = new JPopupMenu();
		menu.setLightWeightPopupEnabled(false); // BVB renders on a heavyweight GL canvas

		// Selection
		menu.add(item(ContextMenuCommand.GRAB, KeyEvent.VK_G, 0, hasPaths, e -> tracer.selectNearest(at, false)));
		menu.add(item(ContextMenuCommand.APPEND, KeyEvent.VK_G, InputEvent.SHIFT_DOWN_MASK, hasPaths,
				e -> tracer.selectNearest(at, true)));
		menu.add(item(ContextMenuCommand.DESELECT_LAST, KeyEvent.VK_G, InputEvent.ALT_DOWN_MASK, hasSelection,
				e -> tracer.deselect(false)));
		menu.add(item(ContextMenuCommand.SELECT_NONE, KeyEvent.VK_G, InputEvent.SHIFT_DOWN_MASK | InputEvent.ALT_DOWN_MASK,
				hasSelection, e -> tracer.deselect(true)));
		menu.addSeparator();

		// Bookmarks and analysis
		final JMenuItem bookmark = item(ContextMenuCommand.BOOKMARK, 0, 0, ui != null && !snt.isStreamMode(),
				e -> bookmarkAt(at));
		if (snt.isStreamMode()) bookmark.setToolTipText("Not available for streamed data");
		menu.add(bookmark);
		menu.add(item(ContextMenuCommand.SHOLL, 0, 0, hasPaths, e -> shollAt(at)));
		menu.addSeparator();

		// Tracing
		final JMenuItem extend = item(ContextMenuCommand.EXTEND, 0, 0, canStart && single != null,
				e -> tracer.extendSelectedPath());
		if (single != null) extend.setText("Continue Extending " + NodeEditCommand.shortName(single));
		menu.add(extend);
		final JMenuItem fork = item(ContextMenuCommand.FORK, 0, 0, canStart && hasPaths, e -> tracer.traceAt(at, true));
		fork.setText(ContextMenuCommand.FORK.label() + " (or Alt+Click)");
		fork.setToolTipText("Starts a branch at the point of the path under the menu");
		menu.add(fork);
		menu.addSeparator();
		menu.add(item(ContextMenuCommand.UNDO_SEGMENT, KeyEvent.VK_Z, 0, inProgress && !tracer.isComputing(),
				e -> tracer.undoLastSegment()));
		menu.add(item(ContextMenuCommand.FINISH, KeyEvent.VK_ENTER, 0, inProgress, e -> tracer.finishPath()));
		final JMenuItem discard = item("Discard Path", KeyEvent.VK_ESCAPE, 0, inProgress, e -> tracer.discardPath());
		IconFactory.assignIcon(discard, IconFactory.GLYPH.TRASH);
		menu.add(discard);
		menu.addSeparator();

		// Pause
		final JCheckBoxMenuItem pauseTracing = new JCheckBoxMenuItem(ContextMenuCommand.PAUSE_TRACING.label(),
				snt.isTracingPaused());
		ContextMenuCommand.PAUSE_TRACING.applyIcon(pauseTracing);
		pauseTracing.setEnabled(ui != null && !inProgress);
		pauseTracing.addActionListener(e -> ui.pauseTracing(pauseTracing.isSelected()));
		menu.add(pauseTracing);
		final JCheckBoxMenuItem pauseSNT = new JCheckBoxMenuItem(ContextMenuCommand.PAUSE_SNT.label(), sntPaused);
		ContextMenuCommand.PAUSE_SNT.applyIcon(pauseSNT);
		pauseSNT.setEnabled(ui != null && !inProgress);
		pauseSNT.addActionListener(e -> ui.pause(pauseSNT.isSelected()));
		menu.add(pauseSNT);

		// SNT paused: only its toggle stays (as in SNT's BVV viewer)
		if (sntPaused) {
			for (final MenuElement me : menu.getSubElements())
				if (me instanceof JMenuItem && me != pauseSNT) ((JMenuItem) me).setEnabled(false);
		}
		return menu;
	}

	private static JMenuItem item(final ContextMenuCommand cmd, final int keyCode, final int modifiers,
			final boolean enabled, final ActionListener l) {
		final JMenuItem item = item(cmd.label(), keyCode, modifiers, enabled, l);
		cmd.applyIcon(item);
		return item;
	}

	/** keyCode: the key shown next to the label (the keys themselves are BvbTracer's), 0 for none */
	private static JMenuItem item(final String label, final int keyCode, final int modifiers, final boolean enabled,
			final ActionListener l) {
		final JMenuItem item = new JMenuItem(label);
		if (keyCode != 0) item.setAccelerator(KeyStroke.getKeyStroke(keyCode, modifiers));
		item.setEnabled(enabled);
		item.addActionListener(l);
		return item;
	}

	// ---- bookmarks and Sholl ----

	/** a bookmark in SNT's Bookmarks tab where the menu was opened (on the volume, as a tracing click) */
	private void bookmarkAt(final Point at) {
		final BigVolumeBrowser bvb = tracer.bvb();
		if (bvb == null) return;
		new SwingWorker<VolumePick, Void>() {
			@Override
			protected VolumePick doInBackground() {
				return bvb.pickVolume(at, tracer.tracingSource());
			}

			@Override
			protected void done() {
				try {
					final VolumePick vp = get();
					if (vp == null) {
						tracer.showStatus("Missed the image");
						return;
					}
					// SNT's frames are 1-based, BVB's timepoints 0-based
					snt.getUI().getBookmarkManager().add(vp.world[0], vp.world[1], vp.world[2], snt.getChannel(),
							bvb.bvvViewer.state().getCurrentTimepoint() + 1);
					tracer.showStatus(String.format("Bookmark added at (%.1f, %.1f, %.1f)", vp.world[0], vp.world[1], vp.world[2]));
				} catch (final Exception ex) {
					tracer.showStatus("Bookmark failed: " + ex.getMessage());
				}
			}
		}.execute();
	}

	/**
	 * Sholl analysis at the node nearest to where the menu was opened, as SNT's BVV viewer: of the selected paths,
	 * or, if none is selected, of the path nearest on the screen
	 */
	private void shollAt(final Point at) {
		final BigVolumeBrowser bvb = tracer.bvb();
		if (bvb == null) return;
		new SwingWorker<Object[], Void>() {
			@Override
			protected Object[] doInBackground() {
				return new Object[] { bvb.pickVolume(at, tracer.tracingSource()), bvb.pickNearestSkeleton(at) };
			}

			@Override
			protected void done() {
				try {
					final Object[] r = get();
					final VolumePick vp = (VolumePick) r[0];
					final SkeletonPick sp = (SkeletonPick) r[1];
					final PathAndFillManager pafm = snt.getPathAndFillManager();
					final Collection<Path> selected = snt.getSelectedPaths();
					final Collection<Path> candidates;
					final double[] near;
					if (!selected.isEmpty()) { // the selected paths, nearest to the volume under the menu
						candidates = selected;
						near = (vp != null) ? vp.world : (sp != null) ? sp.world : null;
					} else { // the path nearest on the screen, at the point of it nearest to the menu
						final Path nearest = (sp == null) ? null : pafm.getPathFromID(sp.branchId);
						candidates = (nearest == null) ? Collections.emptyList() : Collections.singletonList(nearest);
						near = (sp == null) ? null : sp.world;
					}
					final PathAndFillManager.NodeRef ref = (near == null || candidates.isEmpty()) ? null
							: pafm.nearestNodeInUse(candidates, near[0], near[1], near[2]);
					if (ref == null) {
						tracer.showStatus("No nodes to analyze");
						return;
					}
					tracer.showStatus("Sholl analysis at a node of " + ref.path().getName());
					snt.startSholl(ref.path().getNode(ref.index()));
				} catch (final Exception ex) {
					tracer.showStatus("Sholl analysis failed: " + ex.getMessage());
				}
			}
		}.execute();
	}
}
