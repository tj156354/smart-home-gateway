package com.smarthome.service;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class GeoCoderTest {

    private static GeoCoder sample() {
        return new GeoCoder(List.of(
                new GeoCoder.City("北京市", "北京", 39.904, 116.407),
                new GeoCoder.City("上海市", "上海", 31.230, 121.474),
                new GeoCoder.City("深圳市", "广东", 22.543, 114.058)), 150);
    }

    @Test
    void nearestCityWithinRadius() {
        GeoCoder geo = sample();
        assertThat(geo.place(39.91, 116.40)).isEqualTo("北京市");
        assertThat(geo.place(22.55, 114.06)).isEqualTo("深圳市");
    }

    @Test
    void farAwayFallsIntoOtherPlace() {
        GeoCoder geo = sample();
        // 乌鲁木齐附近，距样本城市均 >150km
        assertThat(geo.place(43.82, 87.62)).isNull();
    }

    @Test
    void nearestReturnsDistanceAndAdmin() {
        GeoCoder.Hit hit = sample().nearest(31.23, 121.47);
        assertThat(hit.name()).isEqualTo("上海市");
        assertThat(hit.admin()).isEqualTo("上海");
        assertThat(hit.km()).isLessThan(5);
    }

    @Test
    void haversineKnownDistance() {
        // 北京—上海约 1067km
        double km = GeoCoder.haversineKm(39.904, 116.407, 31.230, 121.474);
        assertThat(km).isBetween(1000.0, 1150.0);
        assertThat(GeoCoder.haversineKm(39.904, 116.407, 39.904, 116.407)).isZero();
    }

    @Test
    void bundledDatasetLoadsAndCoversMajorCities() {
        GeoCoder geo = new GeoCoder(150);
        assertThat(geo.cityCount()).isGreaterThan(100);
        assertThat(geo.place(39.904, 116.407)).isEqualTo("北京市");
        assertThat(geo.place(22.543, 114.058)).isEqualTo("深圳市");
        assertThat(geo.place(31.230, 121.474)).isEqualTo("上海市");
    }

    @Test
    void emptyDatasetYieldsNullPlace() {
        GeoCoder geo = new GeoCoder(List.of(), 150);
        assertThat(geo.place(39.9, 116.4)).isNull();
        assertThat(geo.nearest(39.9, 116.4)).isNull();
    }
}