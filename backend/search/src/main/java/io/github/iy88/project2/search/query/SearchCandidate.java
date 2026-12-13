package io.github.iy88.project2.search.query;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.search.query.SearchDtos.CourseCategory;

/** A recalled course with the hit that ranks it. */
record SearchCandidate(CoursePorts.BrowseCourse course, CourseCategory category, PathCandidate evidence,
        boolean authenticated) { }
