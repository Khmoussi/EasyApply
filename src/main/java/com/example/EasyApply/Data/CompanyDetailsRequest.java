package com.example.EasyApply.Data;

public class CompanyDetailsRequest {
    private String website;
    private String name;
    private String country;
    private String state;
    private String domain;
    /** Stable id from the LinkedIn provider (Harvest id, etc.). */
    private String id;
    private String linkedinUrl;

    /** Optional — set when the row came from Harvest job search. */
    private String jobId;
    private String jobTitle;
    private String jobUrl;
    private String jobLocation;
    /** Truncated LinkedIn job description for job-specific AI letters. */
    private String jobDescription;
    private Boolean easyApply;

    public CompanyDetailsRequest() {
    }

    public CompanyDetailsRequest(String website, String name) {
        this.website = website;
        this.name = name;
    }

    public CompanyDetailsRequest(String website, String name, String country, String state, String domain) {
        this.website = website;
        this.name = name;
        this.country = country;
        this.state = state;
        this.domain = domain;
    }

    public CompanyDetailsRequest(
            String website,
            String name,
            String country,
            String state,
            String domain,
            String id,
            String linkedinUrl
    ) {
        this.website = website;
        this.name = name;
        this.country = country;
        this.state = state;
        this.domain = domain;
        this.id = id;
        this.linkedinUrl = linkedinUrl;
    }

    public String getWebsite() {
        return website;
    }

    public void setWebsite(String website) {
        this.website = website;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getCountry() {
        return country;
    }

    public void setCountry(String country) {
        this.country = country;
    }

    public String getState() {
        return state;
    }

    public void setState(String state) {
        this.state = state;
    }

    public String getDomain() {
        return domain;
    }

    public void setDomain(String domain) {
        this.domain = domain;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getLinkedinUrl() {
        return linkedinUrl;
    }

    public void setLinkedinUrl(String linkedinUrl) {
        this.linkedinUrl = linkedinUrl;
    }

    public String getJobId() {
        return jobId;
    }

    public void setJobId(String jobId) {
        this.jobId = jobId;
    }

    public String getJobTitle() {
        return jobTitle;
    }

    public void setJobTitle(String jobTitle) {
        this.jobTitle = jobTitle;
    }

    public String getJobUrl() {
        return jobUrl;
    }

    public void setJobUrl(String jobUrl) {
        this.jobUrl = jobUrl;
    }

    public String getJobLocation() {
        return jobLocation;
    }

    public void setJobLocation(String jobLocation) {
        this.jobLocation = jobLocation;
    }

    public String getJobDescription() {
        return jobDescription;
    }

    public void setJobDescription(String jobDescription) {
        this.jobDescription = jobDescription;
    }

    public Boolean getEasyApply() {
        return easyApply;
    }

    public void setEasyApply(Boolean easyApply) {
        this.easyApply = easyApply;
    }
}
