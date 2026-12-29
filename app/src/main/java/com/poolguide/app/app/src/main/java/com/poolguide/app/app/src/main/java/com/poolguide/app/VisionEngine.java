package com.poolguide.app;

import android.graphics.Color;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import java.util.ArrayList;
import java.util.List;

public class VisionEngine {

    private static final int CYAN = Color.rgb(35, 220, 255);
    private static final int YELLOW = Color.rgb(255, 210, 45);

    private Bounds table;
    private final List<Pocket> pockets = new ArrayList<>();
    private double scale;

    public static class Prediction {
        public String status = "";
        public final List<Segment> segments = new ArrayList<>();
        public final List<Marker> markers = new ArrayList<>();
    }

    public static class Segment {
        double x1, y1, x2, y2;
        int color;
        boolean dashed;

        Segment(Vec a, Vec b, int color, boolean dashed) {
            x1 = a.x;
            y1 = a.y;
            x2 = b.x;
            y2 = b.y;
            this.color = color;
            this.dashed = dashed;
        }
    }

    public static class Marker {
        double x, y;
        boolean pocket;

        Marker(Vec point, boolean pocket) {
            x = point.x;
            y = point.y;
            this.pocket = pocket;
        }
    }

    private static class Ball {
        double x, y, radius;
        double whiteScore;
        boolean white;

        Ball(double x, double y, double radius) {
            this.x = x;
            this.y = y;
            this.radius = radius;
        }

        Vec position() {
            return new Vec(x, y);
        }
    }

    private static class Vec {
        double x, y;

        Vec(double x, double y) {
            this.x = x;
            this.y = y;
        }

        Vec add(Vec other) {
            return new Vec(x + other.x, y + other.y);
        }

        Vec subtract(Vec other) {
            return new Vec(x - other.x, y - other.y);
        }

        Vec multiply(double value) {
            return new Vec(x * value, y * value);
        }

        double length() {
            return Math.hypot(x, y);
        }

        double dot(Vec other) {
            return x * other.x + y * other.y;
        }

        Vec normalized() {
            double length = length();
            if (length < 0.000001) return new Vec(0, 0);
            return new Vec(x / length, y / length);
        }
    }

    private static class Bounds {
        double left, top, right, bottom;
    }

    private static class Pocket {
        Vec center;
        double radius;

        Pocket(Vec center, double radius) {
            this.center = center;
            this.radius = radius;
        }
    }

    private static class Event {
        static final int WALL = 0;
        static final int BALL = 1;
        static final int POCKET = 2;

        int type;
        Vec point;
        Ball ball;
        Pocket pocket;
        boolean verticalWall;
        double distance;
    }

    public Prediction analyze(Mat rgba, int width, int height) {
        Prediction prediction = new Prediction();

        if (width < height) {
            prediction.status = "Obróć telefon do poziomu";
            return prediction;
        }

        double sx = width / 2340.0;
        double sy = height / 1080.0;
        scale = Math.min(sx, sy);

        configureTable(sx, sy);

        int margin = (int) (45 * scale);
        int left = clamp((int) (table.left - margin), 0, width - 2);
        int top = clamp((int) (table.top - margin), 0, height - 2);
        int right = clamp((int) (table.right + margin), left + 2, width - 1);
        int bottom = clamp((int) (table.bottom + margin), top + 2, height - 1);

        Rect roiRect = new Rect(left, top, right - left, bottom - top);
        Mat roi = rgba.submat(roiRect);
        Mat gray = new Mat();
        Mat hsv = new Mat();
        Mat blurred = new Mat();
        Mat circles = new Mat();
        Mat edges = new Mat();
        Mat lines = new Mat();

        List<Ball> balls = new ArrayList<>();

        try {
            Imgproc.cvtColor(roi, gray, Imgproc.COLOR_RGBA2GRAY);
            Imgproc.cvtColor(roi, hsv, Imgproc.COLOR_RGBA2RGB);
            Imgproc.cvtColor(hsv, hsv, Imgproc.COLOR_RGB2HSV);
            Imgproc.GaussianBlur(gray, blurred, new org.opencv.core.Size(5, 5), 1.4);

            Imgproc.HoughCircles(
                    blurred,
                    circles,
                    Imgproc.HOUGH_GRADIENT,
                    1.2,
                    Math.max(20, 31 * scale),
                    100,
                    22,
                    Math.max(8, (int) (15 * scale)),
                    Math.max(14, (int) (31 * scale))
            );

            for (int i = 0; i < circles.cols(); i++) {
                double[] data = circles.get(0, i);
                if (data == null || data.length < 3) continue;

                double localX = data[0];
                double localY = data[1];
                double radius = data[2];

                if (localX < 0 || localY < 0
                        || localX >= roi.width() || localY >= roi.height()) {
                    continue;
                }

                Ball ball = new Ball(
                        localX + left,
                        localY + top,
                        radius
                );

                ball.whiteScore = calculateWhiteScore(
                        hsv,
                        localX,
                        localY,
                        radius
                );
                balls.add(ball);
            }

            Ball white = null;
            double bestWhiteScore = 0;

            for (Ball ball : balls) {
                if (ball.whiteScore > bestWhiteScore) {
                    bestWhiteScore = ball.whiteScore;
                    white = ball;
                }
            }

            if (white == null || bestWhiteScore < 0.32) {
                prediction.status = "Szukam białej bili…  wykryte bile: " + balls.size();
                return prediction;
            }

            white.white = true;
            Imgproc.Canny(blurred, edges, 55, 150);
            Imgproc.HoughLinesP(
                    edges,
                    lines,
                    1,
                    Math.PI / 360.0,
                    Math.max(35, (int) (65 * scale)),
                    Math.max(60, 95 * scale),
                    Math.max(10, 18 * scale)
            );

            Vec aim = findAimDirection(lines, white, left, top);

            if (aim == null || aim.length() < 0.1) {
                prediction.status = "Szukam linii celowania…  bile: " + balls.size();
                return prediction;
            }

            simulate(
                    prediction,
                    white,
                    balls,
                    aim.normalized()
            );

            prediction.status = "Tory orientacyjne  •  bile: " + balls.size();
            return prediction;

        } finally {
            roi.release();
            gray.release();
            hsv.release();
            blurred.release();
            circles.release();
            edges.release();
            lines.release();
        }
    }

    private void configureTable(double sx, double sy) {
        table = new Bounds();
        table.left = 422 * sx;
        table.top = 248 * sy;
        table.right = 1903 * sx;
        table.bottom = 983 * sy;

        pockets.clear();

        pockets.add(new Pocket(
                new Vec(412 * sx, 232 * sy),
                54 * scale
        ));
        pockets.add(new Pocket(
                new Vec(1169 * sx, 215 * sy),
                48 * scale
        ));
        pockets.add(new Pocket(
                new Vec(1920 * sx, 232 * sy),
                54 * scale
        ));
        pockets.add(new Pocket(
                new Vec(412 * sx, 1008 * sy),
                54 * scale
        ));
        pockets.add(new Pocket(
                new Vec(1169 * sx, 1023 * sy),
                48 * scale
        ));
        pockets.add(new Pocket(
                new Vec(1920 * sx, 1008 * sy),
                54 * scale
        ));
    }

    private double calculateWhiteScore(
            Mat hsv,
            double x,
            double y,
            double radius
    ) {
        Mat area = Mat.zeros(hsv.size(), CvType.CV_8UC1);
        Mat whitePixels = new Mat();
        Mat combined = new Mat();

        try {
            Imgproc.circle(
                    area,
                    new Point(x, y),
                    Math.max(3, (int) (radius * 0.65)),
                    new Scalar(255),
                    -1
            );

            Core.inRange(
                    hsv,
                    new Scalar(0, 0, 145),
                    new Scalar(179, 95, 255),
                    whitePixels
            );

            Core.bitwise_and(whitePixels, area, combined);

            double total = Core.countNonZero(area);
            if (total < 1) return 0;

            return Core.countNonZero(combined) / total;
        } finally {
            area.release();
            whitePixels.release();
            combined.release();
        }
    }

    private Vec findAimDirection(
            Mat lines,
            Ball white,
            int offsetX,
            int offsetY
    ) {
        Vec bestDirection = null;
        double bestScore = -Double.MAX_VALUE;

        for (int i = 0; i < lines.rows(); i++) {
            double[] data = lines.get(i, 0);
            if (data == null || data.length < 4) continue;

            Vec a = new Vec(data[0] + offsetX, data[1] + offsetY);
            Vec b = new Vec(data[2] + offsetX, data[3] + offsetY);

            double length = a.subtract(b).length();
            if (length < 95 * scale) continue;

            double distance = pointSegmentDistance(
                    white.position(),
                    a,
                    b
            );

            if (distance > white.radius + 11 * scale) continue;

            double aDistance = a.subtract(white.position()).length();
            double bDistance = b.subtract(white.position()).length();

            Vec near = aDistance < bDistance ? a : b;
            Vec far = aDistance < bDistance ? b : a;
            Vec direction = far.subtract(near).normalized();

            double forward = Math.max(aDistance, bDistance);
            if (forward < 100 * scale) continue;

            double score = length - distance * 5 + forward * 0.25;

            if (score > bestScore) {
                bestScore = score;
                bestDirection = direction;
            }
        }

        return bestDirection;
    }

    private void simulate(
            Prediction prediction,
            Ball white,
            List<Ball> balls,
            Vec direction
    ) {
        trace(
                prediction,
                white.position(),
                direction,
                white.radius,
                white,
                null,
                balls,
                4,
                1,
                CYAN
        );
    }

    private void trace(
            Prediction prediction,
            Vec start,
            Vec initialDirection,
            double movingRadius,
            Ball self,
            Ball ignore,
            List<Ball> balls,
            int steps,
            int spawnDepth,
            int color
    ) {
        Vec point = start;
        Vec direction = initialDirection.normalized();

        for (int step = 0; step < steps; step++) {
            if (direction.length() < 0.05) return;

            Event event = nearestEvent(
                    point,
                    direction,
                    movingRadius,
                    self,
                    ignore,
                    balls
            );

            if (event == null) return;

            prediction.segments.add(new Segment(
                    point,
                    event.point,
                    color,
                    step > 0
            ));

            if (event.type == Event.POCKET) {
                prediction.markers.add(new Marker(
                        event.pocket.center,
                        true
                ));
                return;
            }

            if (event.type == Event.WALL) {
                if (event.verticalWall) {
                    direction = new Vec(-direction.x, direction.y);
                } else {
                    direction = new Vec(direction.x, -direction.y);
                }

                point = event.point.add(direction.multiply(1.5 * scale));
                continue;
            }

            if (event.type == Event.BALL) {
                prediction.markers.add(new Marker(event.point, false));

                Vec normal = event.ball.position()
                        .subtract(event.point)
                        .normalized();

                if (normal.length() < 0.1) {
                    normal = direction;
                }

                if (spawnDepth > 0) {
                    trace(
                            prediction,
                            event.ball.position(),
                            normal,
                            event.ball.radius,
                            event.ball,
                            self,
                            balls,
                            3,
                            spawnDepth - 1,
                            YELLOW
                    );
                }

                double projection = direction.dot(normal);
                Vec tangent = direction.subtract(
                        normal.multiply(projection)
                );

                if (tangent.length() < 0.065) {
                    return;
                }

                direction = tangent.normalized();
                point = event.point.add(direction.multiply(1.5 * scale));
                ignore = event.ball;
            }
        }
    }

    private Event nearestEvent(
            Vec start,
            Vec direction,
            double movingRadius,
            Ball self,
            Ball ignore,
            List<Ball> balls
    ) {
        Event best = wallEvent(start, direction, movingRadius);
        if (best == null) return null;

        double bestDistance = best.distance;

        for (Ball ball : balls) {
            if (ball == self || ball == ignore) continue;

            double collisionRadius =
                    movingRadius + ball.radius * 0.96;

            double distance = rayCircle(
                    start,
                    direction,
                    ball.position(),
                    collisionRadius
            );

            if (distance > 3 * scale && distance < bestDistance) {
                bestDistance = distance;

                Event event = new Event();
                event.type = Event.BALL;
                event.distance = distance;
                event.ball = ball;
                event.point = start.add(direction.multiply(distance));
                best = event;
            }
        }

        for (Pocket pocket : pockets) {
            double distance = rayCircle(
                    start,
                    direction,
                    pocket.center,
                    pocket.radius
            );

            if (distance > 3 * scale && distance < bestDistance) {
                bestDistance = distance;

                Event event = new Event();
                event.type = Event.POCKET;
                event.distance = distance;
                event.pocket = pocket;
                event.point = start.add(direction.multiply(distance));
                best = event;
            }
        }

        return best;
    }

    private Event wallEvent(Vec start, Vec direction, double radius) {
        double left = table.left + radius;
        double right = table.right - radius;
        double top = table.top + radius;
        double bottom = table.bottom - radius;

        double bestDistance = Double.MAX_VALUE;
        boolean vertical = true;

        if (direction.x > 0.000001) {
            bestDistance = (right - start.x) / direction.x;
            vertical = true;
        } else if (direction.x < -0.000001) {
            bestDistance = (left - start.x) / direction.x;
            vertical = true;
        }

        double horizontalDistance = Double.MAX_VALUE;

        if (direction.y > 0.000001) {
            horizontalDistance = (bottom - start.y) / direction.y;
        } else if (direction.y < -0.000001) {
            horizontalDistance = (top - start.y) / direction.y;
        }

        if (horizontalDistance > 0
                && horizontalDistance < bestDistance) {
            bestDistance = horizontalDistance;
            vertical = false;
        }

        if (bestDistance <= 0 || bestDistance == Double.MAX_VALUE) {
            return null;
        }

        Event event = new Event();
        event.type = Event.WALL;
        event.distance = bestDistance;
        event.verticalWall = vertical;
        event.point = start.add(direction.multiply(bestDistance));
        return event;
    }

    private double rayCircle(
            Vec start,
            Vec direction,
            Vec center,
            double radius
    ) {
        Vec offset = start.subtract(center);

        double b = offset.dot(direction);
        double c = offset.dot(offset) - radius * radius;
        double discriminant = b * b - c;

        if (discriminant < 0) return Double.MAX_VALUE;

        double root = Math.sqrt(discriminant);
        double first = -b - root;
        double second = -b + root;

        if (first > 0) return first;
        if (second > 0) return second;

        return Double.MAX_VALUE;
    }

    private double pointSegmentDistance(Vec point, Vec a, Vec b) {
        Vec segment = b.subtract(a);
        double lengthSquared = segment.dot(segment);

        if (lengthSquared < 0.000001) {
            return point.subtract(a).length();
        }

        double t = point.subtract(a).dot(segment) / lengthSquared;
        t = Math.max(0, Math.min(1, t));

        Vec closest = a.add(segment.multiply(t));
        return point.subtract(closest).length();
    }

    private int clamp(int value, int minimum, int maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }
}
