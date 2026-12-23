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

import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.Point;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.Future;

import javax.swing.BoxLayout;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;

import bvb.core.BigVolumeBrowser;
import bvb.picking.SkeletonPick;
import bvb.picking.VolumePick;
import bvb.shapes.SkeletonData;
import bvb.shapes.SkeletonShape;
import bvvpg.vistools.BvvStackSource;
import ij.measure.Calibration;
import sc.fiji.snt.Path;
import sc.fiji.snt.SNT;
import sc.fiji.snt.SNTUI;
import sc.fiji.snt.SearchProgressCallback;
import sc.fiji.snt.gui.IconFactory;
import sc.fiji.snt.tracing.SearchInterface;
import sc.fiji.snt.util.PointInImage;

/**
 * Tracing by clicking in BigVolumeBrowser, with SNT's tracing modes (as in SNT's BVV viewer):
 * <ul>
 * <li>a click lands in SNT's tracing channel as it is rendered (BVB's volume picking: maximum intensity,
 * volumetric or surface, clipping), the first click starts a path, the next ones add segments, traced by SNT
 * (A* in interactive mode, straight lines in manual mode);</li>
 * <li>a double-click finishes the path and adds it to the Path Manager; Alt+click on an existing path starts
 * a branch from it (BVB's skeleton picking: the branch id is the path id);</li>
 * <li>the path in progress shows as a transient skeleton in BVB; while it exists, BVB does not restart.</li>
 * </ul>
 */
class BvbTracer extends MouseAdapter {

	/** a click that moved less than this (pixels) between press and release, not a drag (rotation) */
	private static final int CLICK_TOLERANCE_PX = 4;

	/** colour of the path in progress */
	private static final int PROGRESS_ARGB = new Color(0, 255, 255).getRGB();

	enum Mode { NONE, MANUAL, INTERACTIVE }

	private final SNT snt;
	private final Bvb viewer;
	private volatile Mode mode = Mode.NONE;

	// the path in progress: tempPath holds the traced segments, previousNode the last click
	private Path tempPath;
	private Path.PathNode previousNode;
	private PointInImage forkPoint;
	private final Deque<Integer> segmentSizes = new ArrayDeque<>();
	private volatile boolean computing;
	private volatile boolean pendingFinish;
	private volatile Future<?> search;
	private SkeletonShape progress;

	private Point pressPoint;
	private boolean pressAltDown;
	private BigVolumeBrowser attachedTo;
	private JLabel status;

	BvbTracer(final SNT snt, final Bvb viewer) {
		this.snt = snt;
		this.viewer = viewer;
	}

	// ---- controls in SNT's card ----

	/** tracing mode buttons (no tracing, manual, interactive), finish, undo and discard, and a status line */
	JComponent controls() {
		final JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 2));
		final ButtonGroup group = new ButtonGroup();
		buttons.add(modeButton(group, Mode.NONE, IconFactory.GLYPH.HAND, "No tracing: clicks rotate and select"));
		buttons.add(modeButton(group, Mode.MANUAL, IconFactory.GLYPH.PEN, "<html>Manual tracing: click to add straight segments,<br>"
				+ "double-click to finish, Alt+click on a path to branch from it"));
		buttons.add(modeButton(group, Mode.INTERACTIVE, IconFactory.GLYPH.ROUTE, "<html>Interactive tracing: click to add segments traced by SNT's search,<br>"
				+ "double-click to finish, Alt+click on a path to branch from it"));
		buttons.add(javax.swing.Box.createHorizontalStrut(8));
		buttons.add(actionButton(IconFactory.GLYPH.CHECK_DOUBLE, "Finish the path (or double-click)", this::finishPath));
		buttons.add(actionButton(IconFactory.GLYPH.UNDO, "Undo the last segment", this::undoLastSegment));
		buttons.add(actionButton(IconFactory.GLYPH.TRASH, "Discard the path in progress", this::discardPath));
		status = new JLabel(" ");
		final JPanel panel = new JPanel();
		panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
		buttons.setAlignmentX(0f);
		status.setAlignmentX(0f);
		panel.add(buttons);
		panel.add(status);
		return panel;
	}

	private JToggleButton modeButton(final ButtonGroup group, final Mode m, final IconFactory.GLYPH glyph, final String tip) {
		final JToggleButton b = new JToggleButton(IconFactory.buttonIcon(glyph, 1.1f), mode == m);
		b.setToolTipText(tip);
		b.setFocusable(false);
		b.addActionListener(e -> setMode(m));
		group.add(b);
		return b;
	}

	private static JButton actionButton(final IconFactory.GLYPH glyph, final String tip, final Runnable action) {
		final JButton b = new JButton(IconFactory.buttonIcon(glyph, 1f));
		b.setToolTipText(tip);
		b.setFocusable(false);
		b.addActionListener(e -> action.run());
		return b;
	}

	private void setMode(final Mode m) {
		if (m == Mode.NONE) discardPath();
		mode = m;
		showStatus(m == Mode.NONE ? " " : (m == Mode.MANUAL ? "Manual tracing" : "Interactive tracing") + ": click to start a path");
	}

	private void showStatus(final String msg) {
		if (status != null) SwingUtilities.invokeLater(() -> status.setText(msg));
	}

	// ---- BVB hooks ----

	/** listens to clicks on BVB's canvas (again after BVB restarts, the canvas is new) */
	void attach(final BigVolumeBrowser bvb) {
		if (attachedTo != null) attachedTo.bvvViewer.getDisplay().getComponent().removeMouseListener(this);
		attachedTo = bvb;
		bvb.bvvViewer.getDisplay().getComponent().addMouseListener(this);
	}

	void detach() {
		discardPath();
		if (attachedTo != null && attachedTo.bvvViewer != null)
			attachedTo.bvvViewer.getDisplay().getComponent().removeMouseListener(this);
		attachedTo = null;
		progress = null;
	}

	/** BVB must not restart while a path is in progress (the transient skeleton would be lost) */
	String restartBlockReason() {
		return isPathInProgress() ? "A path is being traced in SNT (finish or discard it first)." : null;
	}

	boolean isPathInProgress() {
		return previousNode != null || tempPath != null;
	}

	// ---- clicks ----

	@Override
	public void mousePressed(final MouseEvent e) {
		pressPoint = e.getPoint();
		pressAltDown = e.isAltDown();
	}

	@Override
	public void mouseReleased(final MouseEvent e) {
		final Point start = pressPoint;
		pressPoint = null;
		if (start == null || mode == Mode.NONE || !SwingUtilities.isLeftMouseButton(e)) return;
		if (start.distance(e.getPoint()) > CLICK_TOLERANCE_PX) return; // a drag: BVB rotates or pans
		if (isSntBusy()) return;
		if (e.getClickCount() >= 2) {
			if (computing) pendingFinish = true;
			else finishPath();
			return;
		}
		if (computing) return; // a segment is still being traced
		final boolean fork = e.isAltDown() || pressAltDown;
		final Point at = e.getPoint();
		// picking reads pixels: off the Swing thread
		new SwingWorker<Object[], Void>() {
			@Override
			protected Object[] doInBackground() {
				final VolumePick vp = attachedTo.pickVolume(at, tracingSource());
				final SkeletonPick sp = (fork && previousNode == null) ? attachedTo.pickSkeleton(at) : null;
				return new Object[] { vp, sp };
			}

			@Override
			protected void done() {
				try {
					final Object[] r = get();
					onClick((VolumePick) r[0], (SkeletonPick) r[1], fork);
				} catch (final Exception ex) {
					showStatus("Click failed: " + ex.getMessage());
				}
			}
		}.execute();
	}

	/** SNT paused, tracing paused, loading or saving: clicks do nothing (as in SNT's other viewers) */
	private boolean isSntBusy() {
		if (snt.getUI() == null) return false;
		final int state = snt.getUI().getState();
		return state == SNTUI.LOADING || state == SNTUI.SAVING || state == SNTUI.TRACING_PAUSED || state == SNTUI.SNT_PAUSED;
	}

	/** the BVB source of SNT's tracing channel, or null (then any visible volume) */
	private BvvStackSource<?> tracingSource() {
		final List<BvvStackSource<?>> sources = viewer.getImageSources();
		final int c = snt.getChannel() - 1;
		return (c >= 0 && c < sources.size()) ? sources.get(c) : null;
	}

	private void onClick(final VolumePick vp, final SkeletonPick sp, final boolean fork) {
		if (vp == null) {
			showStatus("The click missed the image");
			return;
		}
		final Path.PathNode node = new Path.PathNode(vp.world);
		if (previousNode == null) {
			if (fork && !startFork(sp)) return;
			previousNode = node;
			segmentSizes.clear();
			showProgress();
			showStatus(fork ? "Branching: click to add segments" : "Path started: click to add segments, double-click to finish");
			return;
		}
		traceSegment(previousNode, node, forkPoint);
		previousNode = node;
		forkPoint = null;
	}

	/** an Alt+click on a path: the path's node nearest the click becomes the fork point */
	private boolean startFork(final SkeletonPick sp) {
		final Path parent = (sp == null) ? null : snt.getPathAndFillManager().getPathFromID(sp.branchId);
		if (parent == null || sp.node < 0 || sp.node >= parent.size()) {
			showStatus("No path under the cursor to branch from");
			return false;
		}
		snt.selectPath(parent, false);
		forkPoint = parent.getNode(sp.node);
		return true;
	}

	// ---- tracing ----

	private void traceSegment(final Path.PathNode start, final Path.PathNode end, final PointInImage fork) {
		computing = true;
		final boolean manual = mode == Mode.MANUAL;
		showStatus("Tracing...");
		final SearchProgressCallback callback = new SearchProgressCallback() {
			@Override
			public void pointsInSearch(final SearchInterface source, final long inOpen, final long inClosed) {
				showStatus(String.format("Tracing... %,d nodes explored", inClosed));
			}

			@Override
			public void finished(final SearchInterface source, final boolean success) {
			}

			@Override
			public void threadStatus(final SearchInterface source, final int currentStatus) {
			}
		};
		new SwingWorker<Path, Void>() {
			@Override
			protected Path doInBackground() {
				return manual ? snt.manualTrace(start, end, fork) : snt.autoTrace(start, end, fork, callback, f -> search = f);
			}

			@Override
			protected void done() {
				computing = false;
				final boolean cancelled = search != null && search.isCancelled();
				search = null;
				try {
					final Path segment = get();
					if (segment == null) {
						showStatus(cancelled ? "Search cancelled" : "The segment could not be traced (out of bounds?)");
					} else if (tempPath == null) {
						tempPath = segment;
						segmentSizes.push(segment.size());
					} else {
						final int before = tempPath.size();
						tempPath.add(segment);
						segmentSizes.push(tempPath.size() - before);
					}
					if (segment != null) showStatus("Click to add segments, double-click to finish");
					showProgress();
				} catch (final Exception ex) {
					showStatus("Tracing failed: " + ex.getMessage());
				} finally {
					if (pendingFinish) {
						pendingFinish = false;
						finishPath();
					}
				}
			}
		}.execute();
	}

	/** adds the path in progress to the Path Manager (one click only: a single-point soma) */
	void finishPath() {
		if (!isPathInProgress()) return;
		if (computing) {
			pendingFinish = true;
			return;
		}
		final Path path = (tempPath != null) ? tempPath : onePointPath(previousNode);
		if (path.size() == 1) path.setSWCType(Path.SWC_SOMA);
		path.setCanvasOffset(snt.getActiveCanvasPixelOffset());
		clear();
		snt.getPathAndFillManager().addPath(path);
		snt.updateAllViewers();
		showStatus("Path finished: click to start a new one");
	}

	void undoLastSegment() {
		if (computing) {
			showStatus("A segment is still being traced");
			return;
		}
		if (segmentSizes.isEmpty() || tempPath == null) {
			discardPath();
			return;
		}
		final int n = segmentSizes.pop();
		for (int i = 0; i < n; i++) tempPath.removeNode(tempPath.size() - 1);
		if (tempPath.size() == 0) {
			discardPath();
			return;
		}
		previousNode = new Path.PathNode(tempPath.lastNode());
		forkPoint = null;
		showProgress();
		showStatus("Segment undone");
	}

	void discardPath() {
		final boolean had = isPathInProgress();
		final Future<?> s = search;
		if (s != null) s.cancel(true);
		clear();
		if (had) showStatus("Path discarded");
	}

	private void clear() {
		tempPath = null;
		previousNode = null;
		forkPoint = null;
		pendingFinish = false;
		segmentSizes.clear();
		showProgress();
	}

	private Path onePointPath(final Path.PathNode node) {
		final Calibration cal = snt.getCalibration();
		final Path p = new Path(cal.pixelWidth, cal.pixelHeight, cal.pixelDepth, cal.getUnit());
		p.addNode(node);
		return p;
	}

	/** the path in progress (or the first click) as a transient skeleton in BVB */
	private void showProgress() {
		final BigVolumeBrowser bvb = attachedTo;
		if (bvb == null) return;
		final Path shown = (tempPath != null) ? tempPath : (previousNode != null ? onePointPath(previousNode) : null);
		if (shown == null) {
			if (progress != null) bvb.removeSkeleton(progress);
			progress = null;
			return;
		}
		SkeletonData data = Bvb.toSkeletonData(Collections.singletonList(shown));
		final java.util.Map<Integer, int[]> colors = new java.util.HashMap<>();
		for (final SkeletonData.Branch br : data.branches()) colors.put(br.getId(), new int[] { PROGRESS_ARGB });
		data = data.withBranchColors(colors);
		if (progress == null) progress = bvb.addTransientSkeleton(data);
		else bvb.replaceSkeleton(progress, data);
	}
}
