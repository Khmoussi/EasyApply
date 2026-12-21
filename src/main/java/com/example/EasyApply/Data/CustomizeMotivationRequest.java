package com.example.EasyApply.Data;

public class CustomizeMotivationRequest {
    private String letter;
    /**
     * Campaign search keywords — the domain / field the letter should speak to
     * (e.g. "software engineer", "fintech", "marketing agency").
     */
    private String keywords;
    /** Optional tone hint, e.g. "professional", "warm", "concise". */
    private String tone;
    /** Extra instructions from the user. */
    private String notes;

    /**
     * {@code company} (default) — one general multi-company letter.
     * {@code job} — letter tailored to a specific job posting (keeps jobTitle + companyName placeholders).
     */
    private String mode;
    /** Target job title for job-mode prompt / placeholder guidance. */
    private String jobTitle;
    /** Hiring company for job-mode context (placeholder still companyName). */
    private String companyName;
    /** Job location text from LinkedIn. */
    private String jobLocation;
    /** LinkedIn job URL (optional context for the model). */
    private String jobUrl;
    /** Truncated job description for a more specific rewrite. */
    private String jobDescription;

    public CustomizeMotivationRequest() {
    }

    public String getLetter() {
        return letter;
    }

    public void setLetter(String letter) {
        this.letter = letter;
    }

    public String getKeywords() {
        return keywords;
    }

    public void setKeywords(String keywords) {
        this.keywords = keywords;
    }

    public String getTone() {
        return tone;
    }

    public void setTone(String tone) {
        this.tone = tone;
    }

    public String getNotes() {
        return notes;
    }

    public void setNotes(String notes) {
        this.notes = notes;
    }

    public String getMode() {
        return mode;
    }

    public void setMode(String mode) {
        this.mode = mode;
    }

    public String getJobTitle() {
        return jobTitle;
    }

    public void setJobTitle(String jobTitle) {
        this.jobTitle = jobTitle;
    }

    public String getCompanyName() {
        return companyName;
    }

    public void setCompanyName(String companyName) {
        this.companyName = companyName;
    }

    public String getJobLocation() {
        return jobLocation;
    }

    public void setJobLocation(String jobLocation) {
        this.jobLocation = jobLocation;
    }

    public String getJobUrl() {
        return jobUrl;
    }

    public void setJobUrl(String jobUrl) {
        this.jobUrl = jobUrl;
    }

    public String getJobDescription() {
        return jobDescription;
    }

    public void setJobDescription(String jobDescription) {
        this.jobDescription = jobDescription;
    }

    public boolean isJobMode() {
        return mode != null && "job".equalsIgnoreCase(mode.trim());
    }
}
