package com.smarthome.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 离线逆地理编码：把 GPS 经纬度映射到最近城市名（零网络、零第三方依赖）。
 * 内置 album/cities.tsv（中国全部省会/直辖市/主要地级市 + 世界主要城市，约 250 条，WGS84 市中心坐标），
 * 用 haversine 取最近城市；超过配置半径（默认 150km）返回 null，由调用方归入「其他地点」，
 * 避免把远郊/海外冷门地照片误标到遥远城市。属城市级近似，区县级精细地理留待后续阶段。
 */
@Service
public class GeoCoder {

    private static final Logger log = LoggerFactory.getLogger(GeoCoder.class);
    private static final double EARTH_KM = 6371.0088;

    private final List<City> cities;
    private final double maxKm;

    @Autowired
    public GeoCoder(@Value("${album.geocode-max-km:150}") double maxKm) {
        this(loadCities(), maxKm);
    }

    GeoCoder(List<City> cities, double maxKm) {
        this.cities = List.copyOf(cities);
        this.maxKm = maxKm;
    }

    public record City(String name, String admin, double lat, double lon) {}

    public record Hit(String name, String admin, double km) {}

    /** 最近城市（含距离）；无数据返回 null。 */
    public Hit nearest(double lat, double lon) {
        City best = null;
        double bestKm = Double.MAX_VALUE;
        for (City c : cities) {
            double km = haversineKm(lat, lon, c.lat(), c.lon());
            if (km < bestKm) { bestKm = km; best = c; }
        }
        return best == null ? null : new Hit(best.name(), best.admin(), bestKm);
    }

    /** 地点名：最近城市在半径内返回其名，否则 null（无地点/其他地点）。 */
    public String place(double lat, double lon) {
        Hit hit = nearest(lat, lon);
        return hit == null || hit.km() > maxKm ? null : hit.name();
    }

    public int cityCount() {
        return cities.size();
    }

    static double haversineKm(double lat1, double lon1, double lat2, double lon2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return 2 * EARTH_KM * Math.asin(Math.min(1, Math.sqrt(a)));
    }

    private static List<City> loadCities() {
        List<City> list = new ArrayList<>();
        try (InputStream in = GeoCoder.class.getResourceAsStream("/album/cities.tsv")) {
            if (in == null) {
                log.warn("相册逆地理数据集 album/cities.tsv 缺失，地点分类将全部归入其他地点");
                return list;
            }
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] parts = line.split("\t");
                if (parts.length < 4) continue;
                try {
                    list.add(new City(parts[0].trim(), parts[1].trim(),
                            Double.parseDouble(parts[2].trim()), Double.parseDouble(parts[3].trim())));
                } catch (RuntimeException ignored) {
                    // 单行坐标损坏跳过，不影响其余城市
                }
            }
        } catch (Exception ex) {
            log.warn("加载相册逆地理数据集失败：{}", ex.getMessage());
        }
        return list;
    }
}