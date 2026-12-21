package com.example.EasyApply.sources.data;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Response from GET /linkedin/job
 *
 * @see <a href="https://docs.harvestapi.io/linkedin-api-reference/job/get">Get Job</a>
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class HarvestJobDetailsResponse {
    private Job element;
    private String status;
    private String error;

    public Job getElement() {
        return element;
    }

    public void setElement(Job element) {
        this.element = element;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getError() {
        return error;
    }

    public void setError(String error) {
        this.error = error;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Job {
        private String id;
        private String title;
        private String linkedinUrl;
        private String descriptionText;
        private String descriptionHtml;
        private String employmentType;
        private String workplaceType;
        private String companyName;
        private String companyLink;
        private String companyUniversalName;
        private JobLocation location;

        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public String getTitle() {
            return title;
        }

        public void setTitle(String title) {
            this.title = title;
        }

        public String getLinkedinUrl() {
            return linkedinUrl;
        }

        public void setLinkedinUrl(String linkedinUrl) {
            this.linkedinUrl = linkedinUrl;
        }

        public String getDescriptionText() {
            return descriptionText;
        }

        public void setDescriptionText(String descriptionText) {
            this.descriptionText = descriptionText;
        }

        public String getDescriptionHtml() {
            return descriptionHtml;
        }

        public void setDescriptionHtml(String descriptionHtml) {
            this.descriptionHtml = descriptionHtml;
        }

        public String getEmploymentType() {
            return employmentType;
        }

        public void setEmploymentType(String employmentType) {
            this.employmentType = employmentType;
        }

        public String getWorkplaceType() {
            return workplaceType;
        }

        public void setWorkplaceType(String workplaceType) {
            this.workplaceType = workplaceType;
        }

        public String getCompanyName() {
            return companyName;
        }

        public void setCompanyName(String companyName) {
            this.companyName = companyName;
        }

        public String getCompanyLink() {
            return companyLink;
        }

        public void setCompanyLink(String companyLink) {
            this.companyLink = companyLink;
        }

        public String getCompanyUniversalName() {
            return companyUniversalName;
        }

        public void setCompanyUniversalName(String companyUniversalName) {
            this.companyUniversalName = companyUniversalName;
        }

        public JobLocation getLocation() {
            return location;
        }

        public void setLocation(JobLocation location) {
            this.location = location;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class JobLocation {
        private String linkedinText;

        public String getLinkedinText() {
            return linkedinText;
        }

        public void setLinkedinText(String linkedinText) {
            this.linkedinText = linkedinText;
        }
    }
}
