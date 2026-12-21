package com.example.EasyApply.sources.data;

import java.util.ArrayList;
import java.util.List;

/**
 * Harvest LinkedIn job search request.
 *
 * @see <a href="https://docs.harvestapi.io/linkedin-api-reference/job/search">Search Jobs</a>
 */
public class LinkedInJobSearchRequest {
    private int limit;
    /** 1-based page. */
    private int page = 1;
    private List<String> location;
    private List<String> keywords;
    /** relevance | date */
    private String sortBy;
    /** office, hybrid, remote — comma-separated or list */
    private String workplaceType;
    /** full-time, part-time, contract, temporary, internship */
    private String employmentType;
    /** 24h | week | month */
    private String postedLimit;
    /** internship, entry, associate, mid-senior, director, executive */
    private String experienceLevel;
    /** 40k+, 60k+, … 200k+ */
    private String salary;
    /** true | false — Easy Apply filter */
    private String easyApply;
    private List<String> excludeIds = new ArrayList<>();
    private List<String> excludeLinkedInUrls = new ArrayList<>();
    /** Already-seen job ids from earlier pages. */
    private List<String> excludeJobIds = new ArrayList<>();

    public int getLimit() {
        return limit;
    }

    public void setLimit(int limit) {
        this.limit = limit;
    }

    public int getPage() {
        return page;
    }

    public void setPage(int page) {
        this.page = page;
    }

    public List<String> getLocation() {
        return location;
    }

    public void setLocation(List<String> location) {
        this.location = location;
    }

    public List<String> getKeywords() {
        return keywords;
    }

    public void setKeywords(List<String> keywords) {
        this.keywords = keywords;
    }

    public String getSortBy() {
        return sortBy;
    }

    public void setSortBy(String sortBy) {
        this.sortBy = sortBy;
    }

    public String getWorkplaceType() {
        return workplaceType;
    }

    public void setWorkplaceType(String workplaceType) {
        this.workplaceType = workplaceType;
    }

    public String getEmploymentType() {
        return employmentType;
    }

    public void setEmploymentType(String employmentType) {
        this.employmentType = employmentType;
    }

    public String getPostedLimit() {
        return postedLimit;
    }

    public void setPostedLimit(String postedLimit) {
        this.postedLimit = postedLimit;
    }

    public String getExperienceLevel() {
        return experienceLevel;
    }

    public void setExperienceLevel(String experienceLevel) {
        this.experienceLevel = experienceLevel;
    }

    public String getSalary() {
        return salary;
    }

    public void setSalary(String salary) {
        this.salary = salary;
    }

    public String getEasyApply() {
        return easyApply;
    }

    public void setEasyApply(String easyApply) {
        this.easyApply = easyApply;
    }

    public List<String> getExcludeIds() {
        return excludeIds;
    }

    public void setExcludeIds(List<String> excludeIds) {
        this.excludeIds = excludeIds != null ? excludeIds : new ArrayList<>();
    }

    public List<String> getExcludeLinkedInUrls() {
        return excludeLinkedInUrls;
    }

    public void setExcludeLinkedInUrls(List<String> excludeLinkedInUrls) {
        this.excludeLinkedInUrls = excludeLinkedInUrls != null ? excludeLinkedInUrls : new ArrayList<>();
    }

    public List<String> getExcludeJobIds() {
        return excludeJobIds;
    }

    public void setExcludeJobIds(List<String> excludeJobIds) {
        this.excludeJobIds = excludeJobIds != null ? excludeJobIds : new ArrayList<>();
    }
}
